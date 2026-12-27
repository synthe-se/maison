package maison.box

import java.net.URLEncoder
import java.util.Locale
import kotlin.random.Random
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** How wide a picture must be for its height: a portrait, or a panorama, would be cut to a band of it. */
private val FITTING = 1.3..2.1
/** Below this it is blurred on a television. */
private const val MIN_WIDTH = 1_920
/** Longer than this, an « artist » field is a note on the file, not a name. */
private const val MAX_NAME = 60

private val json = Json { ignoreUnknownKeys = true }

/** A picture for the wall, and the line that credits it. */
internal data class Picture(val url: String, val caption: String, val author: String, val origin: String) {
	val credit get() = listOf(caption, author, origin).filter { it.isNotEmpty() }.joinToString(" · ")
}

/** Reads an address, with the headers it wants. */
internal fun interface Web {
	fun read(url: String, headers: Map<String, String>): String

	fun read(url: String) = read(url, emptyMap())
}

/** Where a beautiful picture comes from: one at random, none when it has none that fits. */
internal fun interface PictureSource {
	fun find(web: Web, random: Random): Picture?
}

/** Every source there is; Unsplash only answers an app that has a key. */
internal fun pictureSources(locale: Locale, unsplashKey: String): List<PictureSource> =
	listOfNotNull(Bing(locale), Commons, unsplashKey.takeIf { it.isNotEmpty() }?.let(::Unsplash))

private fun fits(width: Int, height: Int) = width >= MIN_WIDTH && height > 0 && width.toDouble() / height in FITTING

/** Bing's pictures of the last eight days, told in the box's language. */
internal class Bing(private val locale: Locale) : PictureSource {
	@Serializable private data class Archive(val images: List<Image> = emptyList())
	@Serializable private data class Image(val urlbase: String = "", val copyright: String = "", val wp: Boolean = true)

	override fun find(web: Web, random: Random): Picture? {
		val images = json.decodeFromString<Archive>(web.read("$SITE/HPImageArchive.aspx?format=js&idx=0&n=8&mkt=${locale.toLanguageTag()}")).images
		// wp: those Bing gives as wallpapers
		val image = images.filter { it.wp && it.urlbase.isNotEmpty() }.randomOrNull(random) ?: return null
		// « Where it is (© its author/its agency) »
		val (caption, author) = CREDIT.matchEntire(image.copyright.trim())?.destructured ?: return null
		return Picture("$SITE${image.urlbase}_1920x1080.jpg", caption.trim(), author.trim(), "Bing")
	}

	private companion object {
		const val SITE = "https://www.bing.com"
		val CREDIT = Regex("""(.*?)\s*\(©\s*(.*)\)""")
	}
}

/** Wikimedia Commons' landscapes, among those its community voted the finest. */
internal object Commons : PictureSource {
	private const val API = "https://commons.wikimedia.org/w/api.php?action=query&format=json&formatversion=2"
	private const val TRIED = 20
	/** What a signature on Commons drags behind its name. */
	private val USER_LINKS = Regex("""\s*\(\s*talk\b.*""")
	private val CATEGORIES = listOf("landscapes", "mountains", "coasts", "lakes", "forests", "islands", "volcanoes")

	@Serializable private data class Answer(val query: Query = Query())
	@Serializable private data class Query(val categorymembers: List<Member> = emptyList(), val pages: List<Page> = emptyList())
	@Serializable private data class Member(val title: String)
	@Serializable private data class Page(val title: String, val imageinfo: List<Info> = emptyList())
	@Serializable private data class Info(val width: Int = 0, val height: Int = 0, val thumburl: String = "", val extmetadata: Meta = Meta())
	@Serializable private data class Meta(
		@SerialName("Artist") val artist: Value = Value(),
		@SerialName("LicenseShortName") val license: Value = Value(),
	)
	@Serializable private data class Value(val value: String = "")

	override fun find(web: Web, random: Random): Picture? {
		val category = CATEGORIES.random(random)
		val members = ask(web, "&list=categorymembers&cmtype=file&cmlimit=500&cmtitle=Category:Featured_pictures_of_$category").categorymembers
		if (members.isEmpty()) return null
		val titles = members.shuffled(random).take(TRIED).joinToString("|") { it.title }
		val pages = ask(
			web,
			"&prop=imageinfo&iiprop=url%7Csize%7Cextmetadata&iiurlwidth=$MIN_WIDTH&iiextmetadatafilter=Artist%7CLicenseShortName" +
				"&titles=" + URLEncoder.encode(titles, "UTF-8"),
		).pages
		return pages.shuffled(random).firstNotNullOfOrNull(::picture)
	}

	private fun ask(web: Web, what: String) = json.decodeFromString<Answer>(web.read(API + what)).query

	/** One that dresses a screen, credited in a name and a license; no clean credit, no picture. */
	private fun picture(page: Page): Picture? {
		val info = page.imageinfo.firstOrNull() ?: return null
		val author = words(info.extmetadata.artist.value).replace(USER_LINKS, "")
		val license = info.extmetadata.license.value
		val credited = author.isNotEmpty() && author.length <= MAX_NAME && license.isNotEmpty()
		if (!fits(info.width, info.height) || !credited || info.thumburl.isEmpty()) return null
		return Picture(info.thumburl, caption(page.title), author, "$license, Wikimedia Commons")
	}
}

/** Unsplash's landscapes, for an app that has a key; its rules want the photographer said, and each use counted. */
internal class Unsplash(private val key: String) : PictureSource {
	@Serializable private data class Photo(
		val width: Int = 0,
		val height: Int = 0,
		val description: String? = null,
		val urls: Urls = Urls(),
		val user: User = User(),
		val links: Links = Links(),
	)
	@Serializable private data class Urls(val raw: String = "")
	@Serializable private data class User(val name: String = "")
	@Serializable private data class Links(@SerialName("download_location") val used: String = "")

	override fun find(web: Web, random: Random): Picture? {
		val allowed = mapOf("Authorization" to "Client-ID $key", "Accept-Version" to "v1")
		val photos = json.decodeFromString<List<Photo>>(web.read(RANDOM, allowed))
		val photo = photos.firstOrNull { fits(it.width, it.height) && it.urls.raw.isNotEmpty() && it.user.name.isNotEmpty() } ?: return null
		if (photo.links.used.isNotEmpty()) web.read(photo.links.used, allowed)
		val caption = photo.description.orEmpty().trim().takeIf { it.length <= MAX_NAME }.orEmpty()
		return Picture("${photo.urls.raw}&w=1920&h=1080&fit=crop&fm=jpg&q=85", caption, photo.user.name, "Unsplash")
	}

	private companion object {
		const val RANDOM = "https://api.unsplash.com/photos/random?query=landscape&orientation=landscape&content_filter=high&count=5"
	}
}

/** `File:Vignes près du Pic - 2020.jpg` as a line: its name, without the file. */
internal fun caption(title: String) = title.removePrefix("File:").substringBeforeLast('.').replace('_', ' ')

private val TAG = Regex("<[^>]*>")
private val SPACES = Regex("\\s+")

/** What a bit of HTML says. */
internal fun words(html: String) = html.replace(TAG, " ")
	.replace("&nbsp;", " ").replace("&quot;", "\"").replace("&#039;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")
	.replace(SPACES, " ").trim()
