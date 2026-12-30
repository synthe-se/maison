//! A minimal ADB client, spoken directly to the device over TCP.
//!
//! The Android box exposes `adbd` on port 5555, and the wire protocol is
//! simple enough that talking to it directly beats shipping Google's `adb`
//! binary to an ARMv6 Alpine box — the existing Rust crates all drive the
//! local `adb` *server* (a second daemon on :5037), which is exactly the
//! dependency we are avoiding.
//!
//! Framing is a 24-byte header followed by the payload, all little-endian:
//! command, arg0, arg1, payload length, payload checksum, and a magic word
//! that is the command with every bit flipped. The "checksum" is the plain
//! sum of the payload bytes, not a CRC, despite the field name used in
//! Google's source.
//!
//! Authentication is the interesting part. On connect the device replies with
//! `AUTH TOKEN` carrying 20 random bytes; the client signs them with RSA-2048
//! (PKCS#1 v1.5, SHA-1 DigestInfo — the token *is* the digest, so it is
//! signed pre-hashed) and answers `AUTH SIGNATURE`. A device that has never
//! seen the key rejects that and re-sends its token; the client then sends
//! `AUTH RSAPUBLICKEY`, which is what raises the "Allow USB debugging?"
//! prompt on the television. Accepting it persists the key on the device, so
//! this only happens once.

use std::{sync::Arc, time::Duration};

use rsa::{
    BoxedUint, PrivateKey, PublicKey,
    pkcs1v15::SigningKey,
    pkcs8::{DecodePrivateKey, EncodePrivateKey},
    signature::{SignatureEncoding, hazmat::PrehashSigner},
    traits::PublicKeyParts,
};
use sha1::Sha1;
use tokio::{
    io::{AsyncReadExt, AsyncWriteExt},
    net::TcpStream,
    time::timeout,
};

use axum::body::Bytes;
use futures::{Stream, StreamExt};

use crate::{
    error::{AppError, Refusal},
    net::unreachable,
};

const A_CNXN: u32 = 0x4e58_4e43;
const A_AUTH: u32 = 0x4854_5541;
const A_OPEN: u32 = 0x4e45_504f;
const A_OKAY: u32 = 0x5941_4b4f;
const A_CLSE: u32 = 0x4553_4c43;
const A_WRTE: u32 = 0x4554_5257;

const A_VERSION: u32 = 0x0100_0000;
const MAX_PAYLOAD: u32 = 256 * 1024;

const AUTH_TOKEN: u32 = 1;
const AUTH_SIGNATURE: u32 = 2;
const AUTH_RSAPUBLICKEY: u32 = 3;

const RSA_BITS: u32 = 2048;
/// The device's public-key blob counts 32-bit words, not bytes.
const KEY_WORDS: u32 = RSA_BITS / 32;
/// Most a shell command may print: its output is held whole, and the box is a peer
/// whose stream nothing else bounds.
const MAX_SHELL_OUTPUT: usize = 1024 * 1024;

pub const CONNECT_TIMEOUT: Duration = Duration::from_secs(5);
pub const IO_TIMEOUT: Duration = Duration::from_secs(15);
/// After offering the public key the device shows "Allow USB debugging?" and
/// waits for a human. A session cut short here leaves the key unauthorised,
/// so the prompt gets its own, far longer budget.
pub const AUTHORISE_TIMEOUT: Duration = Duration::from_secs(120);

#[derive(Debug, Clone)]
struct Message {
    command: u32,
    arg0: u32,
    arg1: u32,
    payload: Vec<u8>,
}

impl Message {
    fn new(command: u32, arg0: u32, arg1: u32, payload: Vec<u8>) -> Self {
        Self {
            command,
            arg0,
            arg1,
            payload,
        }
    }

    fn encode(&self) -> Result<Vec<u8>, AppError> {
        let length = wire_length(self.payload.len())?;
        let checksum = self
            .payload
            .iter()
            .fold(0u32, |acc, byte| acc.wrapping_add(u32::from(*byte)));
        let mut out = Vec::with_capacity(24 + self.payload.len());
        out.extend_from_slice(&self.command.to_le_bytes());
        out.extend_from_slice(&self.arg0.to_le_bytes());
        out.extend_from_slice(&self.arg1.to_le_bytes());
        out.extend_from_slice(&length.to_le_bytes());
        out.extend_from_slice(&checksum.to_le_bytes());
        out.extend_from_slice(&(self.command ^ 0xffff_ffff).to_le_bytes());
        out.extend_from_slice(&self.payload);
        Ok(out)
    }
}

/// A length as the wire carries it: 32 bits, and never past the payload size both ends
/// agreed on. Refused, not truncated.
fn wire_length(length: usize) -> Result<u32, AppError> {
    u32::try_from(length)
        .ok()
        .filter(|length| *length <= MAX_PAYLOAD)
        .ok_or_else(|| protocol_error("ADB payload larger than the negotiated max"))
}

/// The box said something ADB does not (or a dropped connection): unreachable, the detail
/// in the log.
fn protocol_error(message: impl Into<String>) -> AppError {
    unreachable(BOX, message.into())
}

/// Our own failure (a key that cannot be made or read): the detail in the log.
fn internal(what: &str, error: impl std::fmt::Display) -> AppError {
    tracing::error!(%error, "{what}");
    Refusal::Internal.into()
}

/// How errors name the box to the client.
const BOX: &str = "Android TV box";

async fn write_message(stream: &mut TcpStream, message: Message) -> Result<(), AppError> {
    timeout(IO_TIMEOUT, stream.write_all(&message.encode()?))
        .await
        .map_err(|_| protocol_error("timed out writing to the ADB device"))?
        .map_err(|error| unreachable(BOX, error))
}

async fn read_message(stream: &mut TcpStream) -> Result<Message, AppError> {
    read_message_within(stream, IO_TIMEOUT).await
}

async fn read_message_within(
    stream: &mut TcpStream,
    budget: Duration,
) -> Result<Message, AppError> {
    let mut header = [0u8; 24];
    timeout(budget, stream.read_exact(&mut header))
        .await
        .map_err(|_| protocol_error("timed out reading from the ADB device"))?
        .map_err(|error| unreachable(BOX, error))?;

    let word = |index: usize| {
        u32::from_le_bytes([
            header[index],
            header[index + 1],
            header[index + 2],
            header[index + 3],
        ])
    };
    let command = word(0);
    if command ^ 0xffff_ffff != word(20) {
        return Err(protocol_error("ADB header failed its magic check"));
    }
    let length = Some(word(12))
        .filter(|length| *length <= MAX_PAYLOAD)
        .and_then(|length| usize::try_from(length).ok())
        .ok_or_else(|| protocol_error("ADB payload larger than the negotiated max"))?;

    let mut payload = vec![0u8; length];
    if length > 0 {
        timeout(IO_TIMEOUT, stream.read_exact(&mut payload))
            .await
            .map_err(|_| protocol_error("timed out reading an ADB payload"))?
            .map_err(|error| unreachable(BOX, error))?;
    }

    Ok(Message::new(command, word(4), word(8), payload))
}

/// Generates a fresh 2048-bit key. Slow on a small host (tens of seconds), so
/// callers must run this off the async runtime and persist the result.
pub fn generate_key() -> Result<PrivateKey, AppError> {
    PrivateKey::new(&mut rand::rng(), RSA_BITS as usize)
        .map_err(|error| internal("could not generate an ADB key", error))
}

pub fn encode_key(key: &PrivateKey) -> Result<Vec<u8>, AppError> {
    key.to_pkcs8_der()
        .map(|der| der.as_bytes().to_vec())
        .map_err(|error| internal("could not serialize the ADB key", error))
}

pub fn decode_key(der: &[u8]) -> Result<PrivateKey, AppError> {
    PrivateKey::from_pkcs8_der(der).map_err(|error| internal("could not read the ADB key", error))
}

/// Android's own public-key encoding, which is neither PKCS#1 nor SPKI: a
/// packed struct of little-endian 32-bit words carrying the modulus plus two
/// values the device's Montgomery reduction needs precomputed — `n0inv` and
/// `rr`. Base64 of that, then a space and a comment, is what `adbd` stores
/// once the user accepts the prompt.
pub fn android_public_key(key: &PrivateKey, comment: &str) -> String {
    use base64::Engine as _;

    let public = PublicKey::from(key);
    let modulus = public.n();

    // rr = R^2 mod n, with R = 2^RSA_BITS — one of the two values the device's
    // Montgomery reduction wants precomputed. The precision has to hold
    // 2^(2*RSA_BITS) before the reduction brings it back down.
    let rr = BoxedUint::one_with_precision(RSA_BITS * 2 + 1)
        .shl(RSA_BITS * 2)
        .rem_vartime(modulus);

    // The blob is little-endian 32-bit words, which is what these repack into.
    const WORDS: usize = KEY_WORDS as usize;
    let to_words = |bytes: &[u8]| {
        let mut words = vec![0u32; WORDS];
        for (index, chunk) in bytes.chunks(4).take(WORDS).enumerate() {
            let mut word = [0u8; 4];
            word[..chunk.len()].copy_from_slice(chunk);
            words[index] = u32::from_le_bytes(word);
        }
        words
    };

    let modulus_words = to_words(&modulus.as_ref().to_le_bytes());
    let rr_words = to_words(&rr.to_le_bytes());

    // n0inv = -(n^-1) mod 2^32, the other precomputed value. Computed here
    // rather than taken from crypto-bigint's `mod_neg_inv`, which is sized to
    // the platform's limb (64-bit on the build machine, 32-bit on a small host) while the
    // blob always wants 32. Newton's iteration doubles the correct bits each
    // round, so five rounds cover all 32.
    let n0 = modulus_words[0];
    let mut inverse = 1u32;
    for _ in 0..5 {
        inverse = inverse.wrapping_mul(2u32.wrapping_sub(n0.wrapping_mul(inverse)));
    }
    let n0inv = inverse.wrapping_neg();

    let mut blob = Vec::with_capacity(4 + 4 + WORDS * 8 + 4);
    blob.extend_from_slice(&KEY_WORDS.to_le_bytes());
    blob.extend_from_slice(&n0inv.to_le_bytes());
    for word in modulus_words {
        blob.extend_from_slice(&word.to_le_bytes());
    }
    for word in rr_words {
        blob.extend_from_slice(&word.to_le_bytes());
    }
    blob.extend_from_slice(&65537u32.to_le_bytes());

    format!(
        "{} {}",
        base64::engine::general_purpose::STANDARD.encode(&blob),
        comment
    )
}

/// The key this host signs the box's tokens with: built once, shared by every connection
/// (a reconnect must not copy the private key).
#[derive(Clone)]
pub struct AdbKey(Arc<SigningKey<Sha1>>);

impl AdbKey {
    pub fn new(key: PrivateKey) -> Self {
        Self(Arc::new(SigningKey::new(key)))
    }

    pub fn private_key(&self) -> &PrivateKey {
        (*self.0).as_ref()
    }

    /// Signs the box's token off the async runtime: RSA-2048 takes a small host's single core
    /// for a noticeable while, and every (re)connect pays it.
    ///
    /// The 20-byte token *is* the SHA-1 digest, so it must be signed pre-hashed. Hashing
    /// it again (the plain `Signer` path) produces a signature the device silently
    /// rejects, falling back to re-sending the public key on every single connection.
    async fn sign(&self, token: Vec<u8>) -> Result<Vec<u8>, AppError> {
        let signer = self.0.clone();
        tokio::task::spawn_blocking(move || {
            signer
                .sign_prehash(&token)
                .map(|signature| signature.to_vec())
        })
        .await?
        .map_err(|error| internal("could not sign the ADB token", error))
    }

    /// The public key as `adbd` stores it, computed off the runtime too (once per box).
    async fn android_public_key(&self) -> Result<String, AppError> {
        let key = self.0.clone();
        Ok(tokio::task::spawn_blocking(move || {
            android_public_key((*key).as_ref(), "maison@maison")
        })
        .await?)
    }
}

/// What the box is asked on the kept connection.
#[derive(Clone, Copy)]
pub enum Ask<'a> {
    /// A shell command.
    Shell(&'a str),
    /// A key pressed, by its name (`KEYCODE_HOME`).
    Key(&'static str),
}

/// Whether the box's banner (`device::ro.product.name=…;features=shell_v2,abb_exec`) lists
/// `feature`.
fn offers(banner: &[u8], feature: &str) -> bool {
    String::from_utf8_lossy(banner)
        .trim_end_matches('\0')
        .split(';')
        .filter_map(|field| field.rsplit_once("features=").map(|(_, list)| list))
        .any(|list| list.split(',').any(|one| one == feature))
}

/// One authenticated connection to `adbd`. Streams are opened one at a time,
/// which is all this module needs and keeps the multiplexing trivial.
pub struct AdbDevice {
    stream: TcpStream,
    next_local_id: u32,
    /// Id of the stream currently open; streams are used one at a time.
    local_id: u32,
    /// Whether it takes `abb_exec` (Android 11 on), as its banner says.
    abb: bool,
}

impl AdbDevice {
    pub async fn connect(address: &str, key: &AdbKey) -> Result<Self, AppError> {
        let stream = timeout(CONNECT_TIMEOUT, TcpStream::connect(address))
            .await
            .map_err(|_| unreachable(BOX, format!("ADB connect to {address} timed out")))?
            .map_err(|error| unreachable(BOX, error))?;
        let mut device = Self {
            stream,
            next_local_id: 1,
            local_id: 0,
            abb: false,
        };
        device.handshake(key).await?;
        Ok(device)
    }

    async fn handshake(&mut self, key: &AdbKey) -> Result<(), AppError> {
        write_message(
            &mut self.stream,
            Message::new(
                A_CNXN,
                A_VERSION,
                MAX_PAYLOAD,
                b"host::features=shell_v2,cmd\0".to_vec(),
            ),
        )
        .await?;

        let mut signed = false;
        let mut offered_key = false;

        loop {
            let budget = if offered_key {
                AUTHORISE_TIMEOUT
            } else {
                IO_TIMEOUT
            };
            let message = read_message_within(&mut self.stream, budget).await?;
            tracing::trace!(
                command = %String::from_utf8_lossy(&message.command.to_le_bytes()),
                arg0 = message.arg0,
                arg1 = message.arg1,
                length = message.payload.len(),
                "ADB handshake message"
            );
            match message.command {
                A_CNXN => {
                    self.abb = offers(&message.payload, "abb_exec");
                    return Ok(());
                }
                A_AUTH if message.arg0 == AUTH_TOKEN => {
                    if !signed {
                        let signature = key.sign(message.payload).await?;
                        write_message(
                            &mut self.stream,
                            Message::new(A_AUTH, AUTH_SIGNATURE, 0, signature),
                        )
                        .await?;
                        signed = true;
                    } else if !offered_key {
                        // The device does not know this key: offer it, which
                        // is what raises the prompt on the television.
                        let mut blob = key.android_public_key().await?.into_bytes();
                        blob.push(0);
                        write_message(
                            &mut self.stream,
                            Message::new(A_AUTH, AUTH_RSAPUBLICKEY, 0, blob),
                        )
                        .await?;
                        offered_key = true;
                    } else {
                        // not a fault of the network: the box does not trust this host yet
                        return Err(crate::util::refused(
                            Refusal::NotConfigured,
                            "ADB authorisation refused: accept the prompt on the TV screen",
                        ));
                    }
                }
                // Anything else before CNXN is noise from a previous session.
                _ => continue,
            }
        }
    }

    /// Opens a stream to `destination` (`shell:…`, `sync:`, …) and returns
    /// its remote id once the device has acknowledged it.
    async fn open(&mut self, destination: &str) -> Result<u32, AppError> {
        let local_id = self.next_local_id;
        self.next_local_id = self.next_local_id.wrapping_add(1).max(1);

        let mut payload = destination.as_bytes().to_vec();
        payload.push(0);
        write_message(&mut self.stream, Message::new(A_OPEN, local_id, 0, payload)).await?;

        loop {
            let message = read_message(&mut self.stream).await?;
            match message.command {
                A_OKAY if message.arg1 == local_id => {
                    self.local_id = local_id;
                    return Ok(message.arg0);
                }
                A_CLSE if message.arg1 == local_id => {
                    return Err(protocol_error(format!(
                        "device refused to open {destination}"
                    )));
                }
                _ => continue,
            }
        }
    }

    /// Writes one payload to an open stream and waits for its acknowledgement.
    /// ADB is strictly lock-step here: sending again before the OKAY arrives
    /// wedges the connection.
    async fn write_stream(&mut self, remote_id: u32, data: &[u8]) -> Result<(), AppError> {
        write_message(
            &mut self.stream,
            Message::new(A_WRTE, self.local_id, remote_id, data.to_vec()),
        )
        .await?;
        loop {
            let message = read_message(&mut self.stream).await?;
            match message.command {
                A_OKAY if message.arg1 == self.local_id => return Ok(()),
                A_CLSE if message.arg1 == self.local_id => {
                    return Err(protocol_error("device closed the stream mid-write"));
                }
                _ => continue,
            }
        }
    }

    /// Runs one shell command and returns everything it wrote (refused past
    /// `MAX_SHELL_OUTPUT`: the connection is then mid-stream, the caller drops it).
    pub async fn shell(&mut self, command: &str) -> Result<String, AppError> {
        self.shell_capped(command, MAX_SHELL_OUTPUT).await
    }

    async fn shell_capped(&mut self, command: &str, max: usize) -> Result<String, AppError> {
        self.output_of(&format!("shell:{command}"), max).await
    }

    /// Presses a key by its name. Over `abb_exec` when the box has it: adbd's own bridge to
    /// Android's services, so no shell nor process is started for a press (~11 ms where
    /// `input` takes ~110). It prints nothing when it went; anything it says is a refusal, and
    /// the shell's `input` is asked instead.
    async fn press(&mut self, key: &str) -> Result<String, AppError> {
        if self.abb {
            let destination = format!("abb_exec:input\0keyevent\0{key}");
            let said = self.output_of(&destination, MAX_SHELL_OUTPUT).await?;
            if said.trim().is_empty() {
                return Ok(said);
            }
            tracing::warn!(
                said = said.trim(),
                "abb took no key: over the shell from now on"
            );
            self.abb = false;
        }
        self.shell(&format!("input keyevent {key}")).await
    }

    /// One request, and what the box printed.
    pub async fn ask(&mut self, ask: Ask<'_>) -> Result<String, AppError> {
        match ask {
            Ask::Shell(command) => self.shell(command).await,
            Ask::Key(name) => self.press(name).await,
        }
    }

    /// Everything a service opened at `destination` writes, to its end.
    async fn output_of(&mut self, destination: &str, max: usize) -> Result<String, AppError> {
        let remote_id = self.open(destination).await?;
        let mut output = Vec::new();
        while let Some(payload) = self.next_payload(max - output.len()).await? {
            output.extend_from_slice(&payload);
        }
        write_message(
            &mut self.stream,
            Message::new(A_CLSE, self.local_id, remote_id, Vec::new()),
        )
        .await?;

        Ok(String::from_utf8_lossy(&output).into_owned())
    }

    /// What the box writes next on our stream, acknowledged (every WRTE must be, or the device
    /// stalls); `None` once it closes the stream. Other streams' messages are passed over. A
    /// payload over `room` is refused before any acknowledgement.
    async fn next_payload(&mut self, room: usize) -> Result<Option<Vec<u8>>, AppError> {
        let local_id = self.local_id;
        loop {
            let message = read_message(&mut self.stream).await?;
            match message.command {
                A_WRTE if message.arg1 == local_id => {
                    if message.payload.len() > room {
                        return Err(protocol_error("the box printed too much"));
                    }
                    write_message(
                        &mut self.stream,
                        Message::new(A_OKAY, local_id, message.arg0, Vec::new()),
                    )
                    .await?;
                    return Ok(Some(message.payload));
                }
                A_CLSE if message.arg1 == local_id => return Ok(None),
                _ => continue,
            }
        }
    }

    /// Pushes a file with the `sync:` service — the transport `adb push` uses —
    /// as its bytes arrive: an upload is passed on chunk by chunk, never held
    /// whole (the host has 512 MB).
    ///
    /// Sync framing is its own little protocol carried inside the stream: a
    /// four-byte id, a little-endian length, then the payload. `SEND` names
    /// the target as `path,mode`, `DATA` carries at most 64 KiB per chunk,
    /// and `DONE` passes the mtime and asks for the verdict.
    pub async fn push_stream<S>(
        &mut self,
        remote_path: &str,
        mut data: S,
        mode: u32,
    ) -> Result<(), AppError>
    where
        S: Stream<Item = Result<Bytes, AppError>> + Unpin,
    {
        const SYNC_CHUNK: usize = 64 * 1024;

        let remote_id = self.open("sync:").await?;
        let local_id = self.local_id;

        let target = format!("{remote_path},{mode}");
        let mut header = Vec::from(*b"SEND");
        header.extend_from_slice(&wire_length(target.len())?.to_le_bytes());
        header.extend_from_slice(target.as_bytes());
        self.write_stream(remote_id, &header).await?;

        // Uploads arrive in chunks of any size: gathered into full DATA frames.
        let mut pending: Vec<u8> = Vec::with_capacity(SYNC_CHUNK);
        loop {
            let next = data.next().await.transpose()?;
            if let Some(bytes) = &next {
                pending.extend_from_slice(bytes);
            }
            let take = if next.is_some() {
                pending.len() - pending.len() % SYNC_CHUNK
            } else {
                pending.len()
            };
            for chunk in pending[..take].chunks(SYNC_CHUNK) {
                let mut frame = Vec::with_capacity(8 + chunk.len());
                frame.extend_from_slice(b"DATA");
                frame.extend_from_slice(&wire_length(chunk.len())?.to_le_bytes());
                frame.extend_from_slice(chunk);
                self.write_stream(remote_id, &frame).await?;
            }
            pending.drain(..take);
            if next.is_none() {
                break;
            }
        }

        let mut done = Vec::from(*b"DONE");
        // mtime; the device only stores it, so a fixed value is fine.
        done.extend_from_slice(&0u32.to_le_bytes());
        self.write_stream(remote_id, &done).await?;

        // The verdict arrives as OKAY or FAIL in a WRTE.
        let mut verdict = Vec::new();
        while verdict.len() < 8
            && let Some(payload) = self.next_payload(usize::MAX).await?
        {
            verdict.extend_from_slice(&payload);
        }

        write_message(
            &mut self.stream,
            Message::new(A_CLSE, local_id, remote_id, Vec::new()),
        )
        .await?;
        // The sync stream is single-use; force a fresh connection next time.
        if verdict.starts_with(b"OKAY") {
            Ok(())
        } else {
            Err(protocol_error(format!(
                "device rejected the file transfer: {}",
                String::from_utf8_lossy(&verdict)
            )))
        }
    }
}

/// A stand-in `adbd` on loopback, for the tests here and in `androidtv`: it accepts the
/// connection without asking for a key, runs `shells` commands per connection (answering
/// each with `output(command)`, one WRTE per chunk), then hangs up.
#[cfg(test)]
pub(crate) mod fake {
    use std::sync::{
        Arc,
        atomic::{AtomicUsize, Ordering},
    };

    use super::*;

    pub(crate) async fn serve(
        shells: usize,
        output: fn(&str) -> Vec<Vec<u8>>,
    ) -> (String, Arc<AtomicUsize>) {
        serve_as(b"device::\0", shells, output).await
    }

    /// The same, introducing itself by `banner`.
    pub(crate) async fn serve_as(
        banner: &'static [u8],
        shells: usize,
        output: fn(&str) -> Vec<Vec<u8>>,
    ) -> (String, Arc<AtomicUsize>) {
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0")
            .await
            .expect("bind");
        let address = listener.local_addr().expect("address").to_string();
        let connections = Arc::new(AtomicUsize::new(0));
        let counted = connections.clone();
        tokio::spawn(async move {
            while let Ok((mut stream, _)) = listener.accept().await {
                counted.fetch_add(1, Ordering::SeqCst);
                tokio::spawn(async move {
                    let _ = session(&mut stream, banner, shells, output).await;
                });
            }
        });
        (address, connections)
    }

    async fn session(
        stream: &mut TcpStream,
        banner: &[u8],
        shells: usize,
        output: fn(&str) -> Vec<Vec<u8>>,
    ) -> Result<(), AppError> {
        read_message(stream).await?;
        write_message(
            stream,
            Message::new(A_CNXN, A_VERSION, MAX_PAYLOAD, banner.to_vec()),
        )
        .await?;
        for remote in 100..100 + shells as u32 {
            let open = read_message(stream).await?;
            let local = open.arg0;
            let command = String::from_utf8_lossy(&open.payload);
            let command = command
                .trim_end_matches('\0')
                .trim_start_matches("shell:")
                .to_string();
            write_message(stream, Message::new(A_OKAY, remote, local, Vec::new())).await?;
            for chunk in output(&command) {
                write_message(stream, Message::new(A_WRTE, remote, local, chunk)).await?;
                read_message(stream).await?;
            }
            write_message(stream, Message::new(A_CLSE, remote, local, Vec::new())).await?;
            read_message(stream).await?;
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn test_key() -> AdbKey {
        AdbKey::new(generate_key().expect("key"))
    }

    /// A length is never truncated onto the wire, nor taken from it past the agreed max.
    #[tokio::test]
    async fn lengths_past_the_max_are_refused_both_ways() {
        assert_eq!(
            wire_length(MAX_PAYLOAD as usize).expect("at the max"),
            MAX_PAYLOAD
        );
        assert!(wire_length(MAX_PAYLOAD as usize + 1).is_err());
        #[cfg(target_pointer_width = "64")]
        assert!(
            wire_length(u32::MAX as usize + 1).is_err(),
            "not wrapped to 0"
        );
        assert!(
            Message::new(A_WRTE, 1, 1, vec![0; MAX_PAYLOAD as usize + 1])
                .encode()
                .is_err()
        );

        // a header announcing more than the max is refused before its payload is sized
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0")
            .await
            .expect("bind");
        let address = listener.local_addr().expect("address");
        tokio::spawn(async move {
            let (mut stream, _) = listener.accept().await.expect("accept");
            let mut header = Vec::new();
            for word in [A_CNXN, 0, 0, MAX_PAYLOAD + 1, 0, A_CNXN ^ 0xffff_ffff] {
                header.extend_from_slice(&word.to_le_bytes());
            }
            let _ = stream.write_all(&header).await;
            tokio::time::sleep(Duration::from_secs(1)).await;
        });
        let mut stream = TcpStream::connect(address).await.expect("connect");
        let error = read_message(&mut stream).await.unwrap_err();
        assert_eq!(
            error.to_string(),
            "device_unreachable: Device unreachable",
            "the detail in the log"
        );
    }

    #[tokio::test]
    async fn shell_output_is_gathered_and_capped() {
        let (address, _) = fake::serve(2, |_| vec![b"abc".to_vec(), b"def".to_vec()]).await;
        let mut device = AdbDevice::connect(&address, &test_key())
            .await
            .expect("connect");
        assert_eq!(device.shell("x").await.expect("shell"), "abcdef");
        let error = device.shell_capped("x", 4).await.unwrap_err();
        assert_eq!(
            error.to_string(),
            "device_unreachable: Device unreachable",
            "the detail in the log"
        );
    }

    #[test]
    fn the_banner_says_what_the_box_takes() {
        let banner =
            b"device::ro.product.name=x;ro.product.model=y;features=shell_v2,abb,abb_exec\0";
        assert!(offers(banner, "abb_exec"));
        assert!(!offers(b"device::features=shell_v2,abb\0", "abb_exec"));
        assert!(!offers(b"device::\0", "abb_exec"));
    }

    const WITH_ABB: &[u8] = b"device::features=shell_v2,abb_exec\0";

    /// A key goes over abb when the box has it, over the shell when it has not or abb refuses
    /// (then for good on that connection). The fake speaks up on what it was not to be asked.
    #[tokio::test]
    async fn a_key_goes_by_the_shortest_way_the_box_takes() {
        fn abb_only(asked: &str) -> Vec<Vec<u8>> {
            assert_eq!(asked, "abb_exec:input\0keyevent\0KEYCODE_HOME");
            vec![]
        }
        fn shell_only(asked: &str) -> Vec<Vec<u8>> {
            assert_eq!(asked, "input keyevent KEYCODE_HOME");
            vec![]
        }
        fn abb_refuses(asked: &str) -> Vec<Vec<u8>> {
            if asked.starts_with("abb_exec:") {
                vec![b"Can't find service: input\n".to_vec()]
            } else {
                shell_only(asked)
            }
        }
        type Said = fn(&str) -> Vec<Vec<u8>>;
        let cases: [(&'static [u8], usize, Said); 3] = [
            (WITH_ABB, 2, abb_only),
            (b"device::\0", 2, shell_only),
            (WITH_ABB, 3, abb_refuses),
        ];
        for (banner, streams, said) in cases {
            let (address, connections) = fake::serve_as(banner, streams, said).await;
            let mut device = AdbDevice::connect(&address, &test_key())
                .await
                .expect("connect");
            for _ in 0..2 {
                device.press("KEYCODE_HOME").await.expect("pressed");
            }
            assert_eq!(connections.load(std::sync::atomic::Ordering::SeqCst), 1);
        }
    }

    #[test]
    fn message_header_is_little_endian_with_summed_payload() {
        let encoded = Message::new(A_OPEN, 7, 0, b"abc".to_vec())
            .encode()
            .expect("small");
        assert_eq!(&encoded[0..4], &A_OPEN.to_le_bytes());
        assert_eq!(&encoded[4..8], &7u32.to_le_bytes());
        assert_eq!(&encoded[12..16], &3u32.to_le_bytes());
        // Checksum is the plain byte sum: 'a' + 'b' + 'c'.
        assert_eq!(&encoded[16..20], &(97u32 + 98 + 99).to_le_bytes());
        assert_eq!(&encoded[20..24], &(A_OPEN ^ 0xffff_ffff).to_le_bytes());
        assert_eq!(&encoded[24..], b"abc");
    }

    #[test]
    fn magic_word_is_the_complement_of_the_command() {
        for command in [A_CNXN, A_AUTH, A_OPEN, A_OKAY, A_CLSE, A_WRTE] {
            let encoded = Message::new(command, 0, 0, Vec::new())
                .encode()
                .expect("empty");
            let magic = u32::from_le_bytes([encoded[20], encoded[21], encoded[22], encoded[23]]);
            assert_eq!(command ^ 0xffff_ffff, magic);
        }
    }

    /// The blob is a fixed-size struct; getting its length or the trailing
    /// exponent wrong is the classic way to have the TV silently ignore the
    /// key and never show the prompt.
    #[test]
    fn android_public_key_blob_has_the_expected_shape() {
        use base64::Engine as _;

        let key = generate_key().expect("key");
        let encoded = android_public_key(&key, "maison@test");
        let (blob, comment) = encoded.split_once(' ').expect("comment is space-separated");
        assert_eq!(comment, "maison@test");

        let decoded = base64::engine::general_purpose::STANDARD
            .decode(blob)
            .expect("valid base64");
        assert_eq!(decoded.len(), 4 + 4 + KEY_WORDS as usize * 4 * 2 + 4);
        assert_eq!(&decoded[0..4], &KEY_WORDS.to_le_bytes());
        assert_eq!(&decoded[decoded.len() - 4..], &65537u32.to_le_bytes());
    }

    /// n0inv is what lets the device do Montgomery reduction; its defining
    /// property is n * n0inv ≡ -1 (mod 2^32).
    #[test]
    fn n0inv_satisfies_its_montgomery_identity() {
        use base64::Engine as _;

        let key = generate_key().expect("key");
        let encoded = android_public_key(&key, "c");
        let blob = base64::engine::general_purpose::STANDARD
            .decode(encoded.split_once(' ').expect("comment").0)
            .expect("valid base64");

        let n0inv = u32::from_le_bytes([blob[4], blob[5], blob[6], blob[7]]);
        let n0 = u32::from_le_bytes([blob[8], blob[9], blob[10], blob[11]]);
        // -1 (mod 2^32) is u32::MAX.
        assert_eq!(n0.wrapping_mul(n0inv), u32::MAX);
    }

    /// The backend's own key (`ADB_KEY_PATH`), which the box already allows: made the way
    /// the backend makes it when there is none yet.
    fn live_key() -> AdbKey {
        let path = crate::config::Config::from_env().adb_key_path;
        AdbKey::new(
            crate::store::load_or_create_secret(
                &path,
                |der| decode_key(der).ok(),
                || {
                    let key = generate_key()?;
                    let der = encode_key(&key)?;
                    Ok((key, der))
                },
            )
            .expect("the backend's ADB key"),
        )
    }

    /// Real handshake against the box. Ignored by default: it needs the
    /// hardware and, on a first run with a fresh key, someone to accept the
    /// prompt on the television.
    #[tokio::test]
    #[ignore]
    async fn live_handshake_against_the_box() {
        let address =
            std::env::var("ADB_TEST_ADDRESS").unwrap_or_else(|_| "192.168.1.30:5555".to_string());
        let key = live_key();

        let mut device = AdbDevice::connect(&address, &key)
            .await
            .expect("handshake should complete (accept the prompt on the TV)");
        let model = device
            .shell("getprop ro.product.model")
            .await
            .expect("shell");
        println!("model = {}", model.trim());
        assert!(!model.trim().is_empty());
    }

    /// Exercises the sync protocol against the real box: push a file, read
    /// it back through the shell, then delete it.
    #[tokio::test]
    #[ignore]
    async fn live_push_round_trip() {
        let address =
            std::env::var("ADB_TEST_ADDRESS").unwrap_or_else(|_| "192.168.1.30:5555".to_string());
        let key = live_key();

        let mut device = AdbDevice::connect(&address, &key).await.expect("connect");
        let payload = b"maison sync check";
        // cut in two, as an upload arrives: the APK install's path
        let chunks = futures::stream::iter([
            Ok(Bytes::from_static(&payload[..5])),
            Ok(Bytes::from_static(&payload[5..])),
        ]);
        device
            .push_stream("/data/local/tmp/maison-sync-check", chunks, 0o644)
            .await
            .expect("push should be accepted");

        let mut shell = AdbDevice::connect(&address, &key).await.expect("connect");
        let read_back = shell
            .shell("cat /data/local/tmp/maison-sync-check")
            .await
            .expect("cat");
        shell
            .shell("rm -f /data/local/tmp/maison-sync-check")
            .await
            .expect("removed");

        assert_eq!(read_back.trim(), String::from_utf8_lossy(payload));
    }

    #[test]
    fn keys_round_trip_through_pkcs8() {
        let key = generate_key().expect("key");
        let der = encode_key(&key).expect("encode");
        assert_eq!(decode_key(&der).expect("decode"), key);
    }
}
