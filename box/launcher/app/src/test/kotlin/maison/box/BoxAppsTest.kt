package maison.box

import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import androidx.test.core.app.ApplicationProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [28])
class BoxAppsTest {
	private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
	private val packages = shadowOf(context.packageManager)

	/** An app with one MAIN activity under [category]. */
	private fun install(name: String, category: String, system: Boolean = false) {
		packages.installPackage(
			PackageInfo().apply {
				packageName = name
				applicationInfo = ApplicationInfo().apply {
					packageName = name
					nonLocalizedLabel = name
					if (system) flags = ApplicationInfo.FLAG_SYSTEM
				}
			},
		)
		val activity = ComponentName(name, "$name.Main")
		packages.addActivityIfNotPresent(activity)
		packages.addIntentFilterForActivity(activity, IntentFilter(Intent.ACTION_MAIN).apply { addCategory(category) })
	}

	private fun read() = runBlocking { BoxApps(context).read() }.associateBy { it.packageName }

	@Test
	fun `a TV app shows, its way in the TV one`() {
		install("com.iris", Intent.CATEGORY_LEANBACK_LAUNCHER)
		val app = assertNotNull(read()["com.iris"])
		assertTrue(app.opens.hasCategory(Intent.CATEGORY_LEANBACK_LAUNCHER))
	}

	/** An uncertified box's store gives Netflix's phone build: installed, it must show. */
	@Test
	fun `a phone app the person installed shows, its icon whole`() {
		install("com.netflix.mediaclient", Intent.CATEGORY_LAUNCHER)
		val app = assertNotNull(read()["com.netflix.mediaclient"])
		assertTrue(app.opens.hasCategory(Intent.CATEGORY_LAUNCHER))
		assertFalse(app.wide)
		assertFalse(app.system)
	}

	@Test
	fun `the system's own phone tools stay out`() {
		install("com.vendor.filebrowser", Intent.CATEGORY_LAUNCHER, system = true)
		assertEquals(null, read()["com.vendor.filebrowser"])
	}

	@Test
	fun `an app with both builds shows once, by its TV way`() {
		install("com.both", Intent.CATEGORY_LEANBACK_LAUNCHER)
		val phone = ComponentName("com.both", "com.both.Phone")
		packages.addActivityIfNotPresent(phone)
		packages.addIntentFilterForActivity(phone, IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) })
		val all = runBlocking { BoxApps(context).read() }.filter { it.packageName == "com.both" }
		assertEquals(1, all.size)
		assertTrue(all.single().opens.hasCategory(Intent.CATEGORY_LEANBACK_LAUNCHER))
	}

	private fun <T : Any> assertNotNull(value: T?): T = kotlin.test.assertNotNull(value)
}
