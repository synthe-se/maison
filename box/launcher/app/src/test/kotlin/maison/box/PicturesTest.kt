package maison.box

import java.util.Locale
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PicturesTest {
	private val asked = mutableListOf<Pair<String, Map<String, String>>>()

	/** A web that answers [pages], each to the addresses that hold its key. */
	private fun web(vararg pages: Pair<String, String>) = Web { url, headers ->
		asked += url to headers
		pages.first { it.first in url }.second
	}

	private fun PictureSource.found(web: Web) = find(web, Random(1))

	private fun bing(copyright: String, wp: Boolean = true) =
		"""{"images":[{"urlbase":"/th?id=OHR.Aurora_FR-FR98","copyright":"$copyright","wp":$wp,"unread":1}]}"""

	@Test
	fun `Bing's picture is asked in the box's language, its credit split`() {
		val picture = Bing(Locale.FRANCE).found(web("HPImageArchive" to bing("Aurore au-dessus d'Ilulissat, Groenland (© nevereverro/Getty Images)")))!!
		assertTrue("mkt=fr-FR" in asked.single().first)
		assertEquals("https://www.bing.com/th?id=OHR.Aurora_FR-FR98_1920x1080.jpg", picture.url)
		assertEquals("Aurore au-dessus d'Ilulissat, Groenland · nevereverro/Getty Images · Bing", picture.credit)
	}

	@Test
	fun `what Bing does not give as a wallpaper, or does not credit, is left`() {
		assertNull(Bing(Locale.FRANCE).found(web("HPImageArchive" to bing("Ici (© X)", wp = false))))
		assertNull(Bing(Locale.FRANCE).found(web("HPImageArchive" to bing("Ici"))))
		assertNull(Bing(Locale.FRANCE).found(web("HPImageArchive" to "{}")))
	}

	private fun commons(width: Int = 7360, height: Int = 4600, artist: String = "<a href='x'>Christian&nbsp;Ferrer</a>", license: String = "CC BY 4.0") = web(
		"categorymembers" to """{"query":{"categorymembers":[{"ns":6,"title":"File:Vignes_du_Pic.jpg"}]}}""",
		"imageinfo" to """{"query":{"pages":[{"title":"File:Vignes_du_Pic.jpg","imageinfo":[{"width":$width,"height":$height,
			"thumburl":"https://upload.wikimedia.org/1920px-Vignes.jpg",
			"extmetadata":{"Artist":{"value":"$artist"},"LicenseShortName":{"value":"$license"}}}]}]}}""",
	)

	@Test
	fun `a featured landscape is taken at the screen's width, credited`() {
		val picture = Commons.found(commons())!!
		assertEquals("https://upload.wikimedia.org/1920px-Vignes.jpg", picture.url)
		assertEquals("Vignes du Pic · Christian Ferrer · CC BY 4.0, Wikimedia Commons", picture.credit)
	}

	@Test
	fun `a signature is its name alone`() =
		assertEquals("Jakub Fryš", Commons.found(commons(artist = "Jakub Fryš (<a>talk</a> · <a>contribs</a>)"))!!.author)

	@Test
	fun `neither a portrait, a panorama nor a small picture`() {
		assertNull(Commons.found(commons(width = 8100, height = 11708)))
		assertNull(Commons.found(commons(width = 12000, height = 3000)))
		assertNull(Commons.found(commons(width = 1200, height = 800)))
	}

	@Test
	fun `no clean credit, no picture`() {
		assertNull(Commons.found(commons(artist = "")))
		assertNull(Commons.found(commons(artist = "NOTE: ".repeat(20))))
		assertNull(Commons.found(commons(license = "")))
	}

	@Test
	fun `an empty category is none`() = assertNull(Commons.found(web("categorymembers" to "{}")))

	@Test
	fun `Unsplash is asked with the key, told of the use, its photographer said`() {
		val photo = """[{"width":6000,"height":4000,"description":null,"urls":{"raw":"https://images.unsplash.com/photo-1?ixid=a"},
			"user":{"name":"Ada L."},"links":{"download_location":"https://api.unsplash.com/photos/1/download"}}]"""
		val picture = Unsplash("KEY").found(web("/random" to photo, "/download" to "{}"))!!
		assertEquals("Ada L. · Unsplash", picture.credit)
		assertTrue(picture.url.startsWith("https://images.unsplash.com/photo-1?ixid=a&w=1920"))
		assertTrue("/download" in asked.last().first)
		assertTrue(asked.all { it.second["Authorization"] == "Client-ID KEY" })
	}

	@Test
	fun `no key, no Unsplash`() {
		assertEquals(2, pictureSources(Locale.FRANCE, "").size)
		assertEquals(3, pictureSources(Locale.FRANCE, "KEY").size)
	}
}
