package com.smartiptv.multiplayer.ui

import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.smartiptv.multiplayer.R
import com.smartiptv.multiplayer.ServiceLocator
import com.smartiptv.multiplayer.databinding.ActivityMainBinding
import com.smartiptv.multiplayer.ui.epg.EpgFragment
import com.smartiptv.multiplayer.ui.home.HomeFragment
import com.smartiptv.multiplayer.ui.library.FavoritesFragment
import com.smartiptv.multiplayer.ui.library.RecentFragment
import com.smartiptv.multiplayer.ui.live.LiveTvFragment
import com.smartiptv.multiplayer.ui.playlist.PlaylistManagerFragment
import com.smartiptv.multiplayer.ui.radio.RadioFragment
import com.smartiptv.multiplayer.ui.settings.SettingsFragment
import com.smartiptv.multiplayer.ui.vod.MoviesFragment
import com.smartiptv.multiplayer.ui.vod.SeriesFragment
import com.smartiptv.multiplayer.work.Scheduler
import kotlinx.coroutines.launch

/** Main shell: left navigation rail (top bar on portrait phones) + content. */
class MainActivity : AppCompatActivity() {
    private lateinit var b: ActivityMainBinding
    private var currentSection = ""

    private val sections by lazy {
        linkedMapOf(
            "home" to b.navHome, "live" to b.navLive, "movies" to b.navMovies, "series" to b.navSeries, "radio" to b.navRadio,
            "epg" to b.navEpg, "favorites" to b.navFavorites, "recent" to b.navRecent, "playlists" to b.navPlaylists, "settings" to b.navSettings,
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)
        if (ServiceLocator.settings.theme == "black") window.decorView.setBackgroundColor(android.graphics.Color.BLACK)
        sections.forEach { (key, view) -> view.setOnClickListener { open(key) } }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    supportFragmentManager.backStackEntryCount > 0 -> supportFragmentManager.popBackStack()
                    currentSection != "home" -> open("home")
                    else -> { isEnabled = false; onBackPressedDispatcher.onBackPressed() }
                }
            }
        })
        open(savedInstanceState?.getString("section") ?: intent.getStringExtra(EXTRA_OPEN_SECTION) ?: "home")
        lifecycleScope.launch {
            ServiceLocator.playlists.ensureBuiltin()
            Scheduler.schedulePeriodic(this@MainActivity)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(EXTRA_OPEN_SECTION)?.let { open(it) }
        if (intent.hasExtra(EXTRA_EPG_CHANNEL)) open("epg")
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("section", currentSection)
    }

    fun open(section: String) {
        val f: Fragment = when (section) {
            "live" -> LiveTvFragment()
            "movies" -> MoviesFragment()
            "series" -> SeriesFragment()
            "radio" -> RadioFragment()
            "epg" -> EpgFragment()
            "favorites" -> FavoritesFragment()
            "recent" -> RecentFragment()
            "playlists" -> PlaylistManagerFragment()
            "settings" -> SettingsFragment()
            else -> HomeFragment()
        }
        currentSection = if (section in sections) section else "home"
        supportFragmentManager.popBackStack(null, androidx.fragment.app.FragmentManager.POP_BACK_STACK_INCLUSIVE)
        supportFragmentManager.beginTransaction().replace(R.id.content, f, currentSection).commit()
        sections.forEach { (k, v) -> v.isActivated = k == currentSection }
    }

    /** Pushes a detail screen (e.g. series episodes) on top of the current section. */
    fun push(f: Fragment) {
        supportFragmentManager.beginTransaction().replace(R.id.content, f).addToBackStack(null).commit()
    }

    fun focusNav() { sections[currentSection]?.requestFocus() }

    @Suppress("unused") private fun View.hide() { visibility = View.GONE }

    companion object {
        const val EXTRA_OPEN_SECTION = "open_section"
        const val EXTRA_EPG_CHANNEL = "epg_channel"
        const val EXTRA_PLAYLIST = "playlist"
    }
}
