package maison.box

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** The favorites as they are saved; none saved is no choice made yet, not the same as not read yet. */
internal data class Chosen(val saved: String?)

/**
 * The favorites ahead of the disk: a choice shows at once and is kept behind, so one carried with an
 * arrow held moves at each step, however slow the box's storage. On [scope]'s one thread (the main one).
 */
internal class Favorites(private val store: DataStore<Preferences>, private val scope: CoroutineScope) {
	private val current = MutableStateFlow<Chosen?>(null)
	private var writing = 0

	val chosen: Flow<Chosen> = current.filterNotNull()

	init {
		// Maison sets them too; while ours are on their way to the disk, what it still says is old
		scope.launch {
			store.data.map { Chosen(it[Keys.FAVORITES]) }.distinctUntilChanged().collect { if (writing == 0) current.value = it }
		}
	}

	/** Each write takes the latest choice: those a newer one overtook cost nothing. */
	fun choose(favorites: List<String>) {
		current.value = Chosen(favorites.saved())
		writing++
		scope.launch {
			try {
				store.edit { it[Keys.FAVORITES] = current.value?.saved ?: favorites.saved() }
			} finally {
				writing--
			}
			if (writing == 0) current.value = Chosen(store.data.first()[Keys.FAVORITES])
		}
	}
}
