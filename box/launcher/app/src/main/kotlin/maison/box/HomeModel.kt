package maison.box

import android.app.Application
import androidx.compose.runtime.Immutable
import androidx.datastore.preferences.core.Preferences
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import maison.box.ui.Backdrop
import maison.box.ui.backdrop
import java.time.LocalDate

/** What the home shows. */
@Immutable
internal data class HomeState(
	val apps: List<BoxApp> = emptyList(),
	val favorites: List<String> = emptyList(),
	val house: House? = null,
	val wallpaper: Backdrop? = null,
	val credit: String? = null,
	val settingsName: String = "",
)

/** What a wallpaper is made of: another day's picture, or the night's veil, makes another. */
private data class Look(val day: String?, val night: Boolean)

/**
 * What the home shows, made only while it is on the screen: behind another app nothing here is computed,
 * whatever Maison says meanwhile. The last state stays, and the return starts from it.
 */
internal class HomeModel(application: Application) : AndroidViewModel(application) {
	private val context get() = getApplication<Application>()
	private val boxApps = BoxApps(application)
	private val store = application.boxStore
	private val apps = MutableStateFlow(emptyList<BoxApp>())
	private val favorites = Favorites(store, viewModelScope)
	private var wallpaper: Pair<Look, Backdrop?>? = null

	// the last one first: neither the apps nor the time wait for a picture
	private val wallpapers = store.data
		.map { Look(it[Keys.PICTURE_DAY], it.freshHouse()?.night == true) }
		.distinctUntilChanged()
		.map { look -> (wallpaper?.takeIf { it.first == look } ?: (look to made(look)).also { wallpaper = it }).second }
		.onStart { emit(wallpaper?.second) }

	val state: StateFlow<HomeState> = combine(apps, store.data, wallpapers, favorites.chosen) { apps, saved, picture, chosen ->
		HomeState(
			apps,
			favoritesOf(chosen.saved, apps),
			saved.freshHouse(),
			picture,
			saved[Keys.PICTURE_CREDIT],
			boxApps.settings?.first.orEmpty(),
		)
	}.stateIn(viewModelScope, SharingStarted.WhileSubscribed(), HomeState())

	val settings get() = boxApps.settings?.second

	private suspend fun made(look: Look): Backdrop? {
		val screen = context.resources.displayMetrics
		val picture = keptPicture(context) ?: return null
		return withContext(Dispatchers.Default) {
			backdrop(picture, look.night, screen.widthPixels, screen.heightPixels).also { picture.recycle() }
		}
	}

	/** Each return home: what was installed or removed, Maison's silence, the day's picture. */
	fun refresh() {
		viewModelScope.launch {
			apps.value = withContext(Dispatchers.Default) { boxApps.read() }
			if (store.data.first()[Keys.PICTURE_DAY] != LocalDate.now().toString()) askPicture(context)
		}
	}

	fun favor(chosen: List<String>) = favorites.choose(chosen)
}

private fun Preferences.freshHouse() = fresh(house(), System.currentTimeMillis())
