package com.smartiptv.multiplayer.ui.settings

import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import androidx.preference.ListPreference
import androidx.preference.PreferenceFragmentCompat
import com.smartiptv.multiplayer.BuildConfig
import com.smartiptv.multiplayer.R
import com.smartiptv.multiplayer.ServiceLocator
import com.smartiptv.multiplayer.caption.CaptionModel
import com.smartiptv.multiplayer.caption.Downloadable
import com.smartiptv.multiplayer.caption.TranslationPack
import com.smartiptv.multiplayer.core.DiagLog
import com.smartiptv.multiplayer.core.Http
import com.smartiptv.multiplayer.core.Settings
import com.smartiptv.multiplayer.ui.common.toast
import com.smartiptv.multiplayer.ui.drm.DrmReportActivity
import com.smartiptv.multiplayer.work.Scheduler
import kotlinx.coroutines.launch

class SettingsFragment : PreferenceFragmentCompat(), SharedPreferences.OnSharedPreferenceChangeListener {

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.preferences, rootKey)
        findPreference<ListPreference>(Settings.K_DEFAULT_PLAYLIST)?.let { pref ->
            lifecycleScope.launch {
                val all = ServiceLocator.playlists.all()
                pref.entries = (listOf("—") + all.map { it.name }).toTypedArray()
                pref.entryValues = (listOf("0") + all.map { it.id.toString() }).toTypedArray()
            }
        }
        click("epg_now") { Scheduler.refreshEpgNow(requireContext()); requireContext().toast(getString(R.string.working)) }
        click("health_now") { Scheduler.checkHealth(requireContext(), 0); requireContext().toast(getString(R.string.health_checking)) }
        click("caption_models") { manageModels() }
        click("drm_report") { startActivity(Intent(requireContext(), DrmReportActivity::class.java)) }
        click("view_logs") {
            AlertDialog.Builder(requireContext()).setTitle(R.string.diagnostics)
                .setMessage(DiagLog.lines().take(150).joinToString("\n").ifEmpty { getString(R.string.empty) })
                .setPositiveButton(R.string.ok, null).setNeutralButton(R.string.clear) { _, _ -> DiagLog.clear() }.show()
        }
        click("clear_history") { lifecycleScope.launch { ServiceLocator.content.clearHistory(); requireContext().toast(getString(R.string.ok)) } }
        click("about") {
            AlertDialog.Builder(requireContext()).setTitle(R.string.app_name).setMessage(
                "Version ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})\n\n" +
                    "A media player for playlists you are authorised to use. It does not provide channels, " +
                    "does not bypass DRM, subscriptions or geo-restrictions, and never stores raw DRM keys.\n\n" +
                    "Engine: AndroidX Media3 ExoPlayer · minimum Android 6.0 (API 23)."
            ).setPositiveButton(R.string.ok, null).show()
        }
    }

    /** Lists the speech models for live captions: tap one to download it or delete it. */
    private fun manageModels() {
        val models = ServiceLocator.captionModels
        val all: List<Downloadable> = CaptionModel.entries + TranslationPack
        val labels = all.map { m ->
            val name = if (m == TranslationPack) getString(R.string.cc_pack_title) else "Whisper ${m.id}"
            "$name · ${m.sizeMb} MB" + if (models.isInstalled(m)) " · ✓ ${getString(R.string.cc_installed)}" else ""
        }.toTypedArray()
        AlertDialog.Builder(requireContext()).setTitle(R.string.cc_models).setItems(labels) { _, w ->
            val m = all[w]
            if (models.isInstalled(m)) {
                AlertDialog.Builder(requireContext()).setMessage(getString(R.string.cc_delete_model, "${m.id} (${m.sizeMb} MB)"))
                    .setPositiveButton(R.string.delete) { _, _ -> ServiceLocator.captions.stop(); models.delete(m) }
                    .setNegativeButton(R.string.cancel, null).show()
            } else if (models.isDownloading) {
                requireContext().toast(getString(R.string.cc_wait_download))
            } else {
                models.start(m)
                if (m is CaptionModel) ServiceLocator.settings.captionModel = m.id
                requireContext().toast(getString(R.string.cc_downloading, 0))
            }
        }.setNegativeButton(R.string.ok, null).show()
    }

    private fun click(key: String, block: () -> Unit) {
        findPreference<androidx.preference.Preference>(key)?.setOnPreferenceClickListener { block(); true }
    }

    override fun onSharedPreferenceChanged(p: SharedPreferences, key: String?) {
        when (key) {
            Settings.K_TIMEOUT -> Http.reconfigure(ServiceLocator.settings.networkTimeoutSec.toLong())
            Settings.K_DIAG -> DiagLog.enabled = ServiceLocator.settings.diagnostics
            Settings.K_EPG_REFRESH, Settings.K_HEALTH_DAILY -> Scheduler.schedulePeriodic(requireContext())
            // Player settings apply to a freshly built player (single instance is rebuilt).
            Settings.K_BUFFER, Settings.K_DECODER, Settings.K_AUDIO_LANG, Settings.K_SUB_LANG -> ServiceLocator.player.release()
            Settings.K_THEME -> activity?.recreate()
        }
    }

    override fun onResume() { super.onResume(); preferenceManager.sharedPreferences?.registerOnSharedPreferenceChangeListener(this) }
    override fun onPause() { super.onPause(); preferenceManager.sharedPreferences?.unregisterOnSharedPreferenceChangeListener(this) }
}
