package com.smartiptv.multiplayer

import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.smartiptv.multiplayer.ui.MainActivity
import com.smartiptv.multiplayer.ui.drm.DrmReportActivity
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** Opens every section of the app on Android 6 (API 23) to catch crashes in UI code. */
@RunWith(RobolectricTestRunner::class)
class UiSmokeTest {
    @Test fun `every navigation section opens without crashing`() {
        val ctl = Robolectric.buildActivity(MainActivity::class.java).setup()
        val a = ctl.get()
        for (s in listOf("live", "movies", "series", "radio", "epg", "favorites", "recent", "playlists", "settings", "home")) {
            a.open(s)
            shadowOf(Looper.getMainLooper()).idle()
            assertNotNull(s, a.supportFragmentManager.findFragmentByTag(s))
        }
        ctl.pause().stop().destroy()
    }

    @Test fun `DRM compatibility screen opens`() {
        val i = Intent(ApplicationProvider.getApplicationContext(), DrmReportActivity::class.java)
        val ctl = Robolectric.buildActivity(DrmReportActivity::class.java, i).setup()
        shadowOf(Looper.getMainLooper()).idle()
        ctl.pause().stop().destroy()
    }
}
