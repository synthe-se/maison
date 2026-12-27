package maison.box

import android.app.Application
import androidx.compose.runtime.Immutable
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

internal class HomeModel(application: Application) : AndroidViewModel(application) {
	private val context get() = getApplication<Application>()
	private val boxApps = BoxApps(application)
	private val store = application.boxStore
	private val apps = MutableStateFlow(emptyList<BoxApp>())
	private val wallpaper = MutableStateFlow<Backdrop?>(null)

	private val favorites = Favorites(store, viewModelScope)

	val state: StateFlow<HomeState> = combine(apps, store.data, wallpaper, favorites.chosen) { apps, saved, picture, chosen ->
		HomeState(
			apps,
			favoritesOf(chosen.saved, apps),
			fresh(saved.house(), System.currentTimeMillis()),
			picture,
			saved[Keys.PICTURE_CREDIT],
			boxApps.settings?.first.orEmpty(),
		)
	}.stateIn(viewModelScope, SharingStarted.Eagerly, HomeState())

	val settings get() = boxApps.settings?.second

	init {
		viewModelScope.launch {
			val looks = store.data.map { it[Keys.PICTURE_DAY] to (fresh(it.house(), System.currentTimeMillis())?.night == true) }
			looks.distinctUntilChanged().collect { (_, night) ->
				val screen = context.resources.displayMetrics
				wallpaper.value = keptPicture(context)?.let {
					withContext(Dispatchers.Default) { backdrop(it, night, screen.widthPixels, screen.heightPixels) }
				}
			}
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
