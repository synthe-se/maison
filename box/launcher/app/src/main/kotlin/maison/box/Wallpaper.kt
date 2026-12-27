package maison.box

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.datastore.preferences.core.edit
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate
import java.util.Locale
import kotlin.random.Random

/** Wikimedia answers 403 to a client that does not say who it is. */
private const val USER_AGENT = "MaisonBox/0.1 (https://github.com/uplg/maison) launcher"
private const val TIMEOUT_MS = 15_000
private const val PICTURE = "wallpaper.jpg"
private const val WORK = "wallpaper"
/** Then it waits for the next return home, which asks again: no retry goes on for days behind the other apps. */
private const val RETRIES = 3

private fun picture(context: Context) = File(context.filesDir, PICTURE)

/** The kept picture, or none yet: the plain ground then. */
internal suspend fun keptPicture(context: Context): Bitmap? = withContext(Dispatchers.IO) {
	picture(context).takeIf(File::isFile)?.let { BitmapFactory.decodeFile(it.path) }
}

/** Asks for [today]'s picture: when the network is there, retried by WorkManager, once. */
internal fun askPicture(context: Context) {
	val request = OneTimeWorkRequestBuilder<WallpaperWorker>()
		.setConstraints(Constraints(requiredNetworkType = NetworkType.CONNECTED))
		.build()
	WorkManager.getInstance(context).enqueueUniqueWork(WORK, ExistingWorkPolicy.KEEP, request)
}

/** Fetches a picture from a source drawn at random, the others when it fails, and keeps it; the last one stays when they all do. */
class WallpaperWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
	override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
		runCatching { fetch() }.fold({ Result.success() }, { if (runAttemptCount < RETRIES) Result.retry() else Result.failure() })
	}

	private suspend fun fetch() {
		val today = LocalDate.now()
		val last = applicationContext.boxStore.data.first()[Keys.PICTURE_CREDIT]
		val web = Web { url, headers -> get(url, headers).decodeToString() }
		val (chosen, bytes) = pictureSources(Locale.getDefault(), BuildConfig.UNSPLASH_KEY).shuffled().firstNotNullOf { source ->
			runCatching { source.find(web, Random)?.takeIf { it.credit != last }?.let { it to photo(it.url) } }.getOrNull()
		}
		val kept = picture(applicationContext)
		val fresh = File(kept.path + ".new")
		fresh.writeBytes(bytes)
		check(fresh.renameTo(kept)) { "the picture was not kept" }
		applicationContext.boxStore.edit {
			it[Keys.PICTURE_DAY] = today.toString()
			it[Keys.PICTURE_CREDIT] = chosen.credit
		}
	}

	/** The picture's bytes, once they are known to be one: a page of excuses is not kept for a day. */
	private fun photo(url: String) = get(url).also { bytes ->
		val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
		BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
		check(bounds.outWidth > 0) { "not a picture" }
	}

	private fun get(url: String, headers: Map<String, String> = emptyMap()): ByteArray {
		val connection = URL(url).openConnection() as HttpURLConnection
		connection.connectTimeout = TIMEOUT_MS
		connection.readTimeout = TIMEOUT_MS
		connection.setRequestProperty("User-Agent", USER_AGENT)
		headers.forEach(connection::setRequestProperty)
		try {
			return connection.inputStream.use { it.readBytes() }
		} finally {
			connection.disconnect()
		}
	}
}
