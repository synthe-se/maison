package maison.box

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Rule
import org.junit.rules.TemporaryFolder

private const val WAIT_MS = 5_000L

class FavoritesTest {
	@get:Rule
	val folder = TemporaryFolder()

	private fun run(test: suspend (Favorites, androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences>) -> Unit) {
		Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { main ->
			val scope = CoroutineScope(main + Job())
			val store = PreferenceDataStoreFactory.create { folder.newFolder().resolve("box.preferences_pb") }
			runBlocking {
				withTimeout(WAIT_MS) { withContext(main) { test(Favorites(store, scope), store) } }
			}
			scope.cancel()
		}
	}

	@Test
	fun `a choice shows before the disk has it, the last of many is the one kept`() = run { favorites, store ->
		assertEquals(null, favorites.chosen.first().saved)
		for (row in listOf(listOf("b", "a"), listOf("b", "c", "a"), listOf("c"))) {
			favorites.choose(row)
			assertEquals(row.saved(), favorites.chosen.first().saved)
		}
		store.data.first { it[Keys.FAVORITES] == "c" }
		assertEquals("c", favorites.chosen.first().saved)
	}

	@Test
	fun `what Maison sets shows too`() = run { favorites, store ->
		favorites.choose(listOf("a"))
		store.data.first { it[Keys.FAVORITES] == "a" }
		store.edit { it[Keys.FAVORITES] = "x,y" }
		assertEquals("x,y", favorites.chosen.first { it.saved == "x,y" }.saved)
	}
}
