package maison.box

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Build
import android.provider.Settings
import android.util.DisplayMetrics
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import maison.box.ui.Measure
import maison.box.ui.still

/** An app of the box, as its tiles show it. */
@Immutable
internal data class BoxApp(
	val packageName: String,
	val name: String,
	/** Its still as the tile draws it, card and corners included. */
	val picture: ImageBitmap,
	/** Part of the system: it cannot go. */
	val system: Boolean,
	val opens: Intent,
	val updatedAt: Long,
	/** A TV banner, 16:9; else a phone app's square icon, shown whole. */
	val wide: Boolean = true,
)

/**
 * The box's TV apps, and the phone apps the person installed, read from the system; a picture already
 * made is kept while the app is the same. The phone ones count because an uncertified box's store
 * gives the phone builds (Netflix, Prime Video): Google's home hides them, a box's own shows them, and
 * a mouse drives them.
 */
internal class BoxApps(private val context: Context) {
	private val packages = context.packageManager
	private val made = ConcurrentHashMap<String, BoxApp>()

	/** The settings' name, and the way there. */
	val settings: Pair<String, Intent>? by lazy {
		val intent = Intent(Settings.ACTION_SETTINGS)
		intent.resolveActivity(packages)?.let { packages.applicationName(it.packageName) to intent }
	}

	/** On every core: at the first start, each still is made. */
	suspend fun read(): List<BoxApp> = coroutineScope {
		val settings = Intent(Settings.ACTION_SETTINGS).resolveActivity(packages)?.packageName
		val tv = packages.queryActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER))
		// the system's own phone activities stay out: tools a TV home has no use for
		val phone = packages.queryActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER))
			.filter { it.activityInfo.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM == 0 }
		(tv + phone)
			.map { it.activityInfo.applicationInfo }
			.distinctBy { it.packageName }
			.filter { it.packageName != context.packageName && it.packageName != settings }
			.map { async { app(it) } }
			.awaitAll()
			.filterNotNull()
			.sortedBy { it.name.lowercase(Locale.getDefault()) }
	}

	private fun app(info: ApplicationInfo): BoxApp? {
		val updatedAt = packages.lastUpdate(info.packageName)
		made[info.packageName]?.takeIf { it.updatedAt == updatedAt }?.let { return it }
		val opens = packages.getLeanbackLaunchIntentForPackage(info.packageName)
			?: packages.getLaunchIntentForPackage(info.packageName)
			?: return null
		val banner = banner(info)
		return BoxApp(
			info.packageName,
			packages.getApplicationLabel(info).toString(),
			(banner ?: packages.getApplicationIcon(info)).asStill(wide = banner != null),
			info.flags and ApplicationInfo.FLAG_SYSTEM != 0,
			opens,
			updatedAt,
			wide = banner != null,
		).also { made[info.packageName] = it }
	}

	/** Its whole still, made once (ui/Baked.kt). A drawable of no size of its own is given a tile's. */
	private fun Drawable.asStill(wide: Boolean): ImageBitmap {
		val density = context.resources.displayMetrics.density
		val drawn = if (intrinsicWidth > 0 && intrinsicHeight > 0) {
			toBitmap()
		} else {
			toBitmap((Measure.stillW.value * density).roundToInt(), (Measure.stillH.value * density).roundToInt())
		}
		return still(drawn.asImageBitmap(), wide, density)
	}

	/** Its TV banner at the largest density it has; a phone app has none. */
	private fun banner(info: ApplicationInfo) = info.banner.takeIf { it != 0 }?.let {
		packages.getResourcesForApplication(info).getDrawableForDensity(it, DisplayMetrics.DENSITY_XXXHIGH, null)
	}

	private fun PackageManager.applicationName(name: String) = getApplicationLabel(applicationInfo(name)).toString()
}

// The flag-less forms went deprecated with Android 13: one place keeps both.
private val TIRAMISU = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

@Suppress("DEPRECATION")
private fun PackageManager.queryActivities(intent: Intent) =
	if (TIRAMISU) queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0)) else queryIntentActivities(intent, 0)

@Suppress("DEPRECATION")
private fun PackageManager.lastUpdate(name: String) =
	(if (TIRAMISU) getPackageInfo(name, PackageManager.PackageInfoFlags.of(0)) else getPackageInfo(name, 0)).lastUpdateTime

@Suppress("DEPRECATION")
private fun PackageManager.applicationInfo(name: String) =
	if (TIRAMISU) getApplicationInfo(name, PackageManager.ApplicationInfoFlags.of(0)) else getApplicationInfo(name, 0)
