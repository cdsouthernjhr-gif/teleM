package com.smartiptv.multiplayer.ui.drm

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.smartiptv.multiplayer.R
import com.smartiptv.multiplayer.core.Http
import com.smartiptv.multiplayer.databinding.ActivityDrmBinding
import com.smartiptv.multiplayer.drm.CheckStatus
import com.smartiptv.multiplayer.drm.DeviceDrmProbe
import com.smartiptv.multiplayer.drm.DrmCompatibility
import com.smartiptv.multiplayer.model.DrmScheme
import com.smartiptv.multiplayer.player.StreamProbe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request

/** DRM compatibility screen (spec §8). Never reports success it did not verify. */
class DrmReportActivity : AppCompatActivity() {
    private lateinit var b: ActivityDrmBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityDrmBinding.inflate(layoutInflater)
        setContentView(b.root)
        b.url.setText(intent.getStringExtra(EXTRA_URL).orEmpty())
        b.license.setText(intent.getStringExtra(EXTRA_LICENSE).orEmpty())
        lifecycleScope.launch {
            val d = withContext(Dispatchers.IO) { DeviceDrmProbe.info() }
            b.device.text = buildString {
                appendLine("Android API level: ${d.apiLevel} (${android.os.Build.VERSION.RELEASE})")
                appendLine("Model: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
                appendLine("DRM schemes: ${d.supportedSchemes.joinToString().ifEmpty { "none" }}")
                if (DrmScheme.WIDEVINE in d.supportedSchemes) {
                    appendLine("Widevine security level: ${d.widevineSecurityLevel.ifEmpty { "unknown" }}")
                    appendLine("Widevine version: ${d.widevineVersion.ifEmpty { "unknown" }}")
                    appendLine("Max HDCP: ${d.hdcpLevel.ifEmpty { "unknown" }}")
                }
                appendLine("CENC (AES-CTR): ${if (d.supportedSchemes.isNotEmpty()) "yes" else "no"}")
                appendLine("CBCS (needs API 25+): ${if (d.apiLevel >= 25 && d.supportedSchemes.isNotEmpty()) "yes" else "no"}")
                appendLine("Video decoders: ${d.decoders.joinToString().ifEmpty { "-" }}")
                append("Secure decoders: ${d.secureDecoders.joinToString().ifEmpty { "-" }}")
            }
            if (b.url.text.isNotBlank()) check()
        }
        b.btnCheck.setOnClickListener { lifecycleScope.launch { check() } }
    }

    private suspend fun check() {
        val url = b.url.text.toString().trim()
        if (url.isEmpty()) return
        val license = b.license.text.toString().trim()
        b.report.text = getString(R.string.loading)
        val declared = runCatching { DrmScheme.valueOf(intent.getStringExtra(EXTRA_SCHEME) ?: "NONE") }.getOrDefault(DrmScheme.NONE)
        val (probe, reachable) = withContext(Dispatchers.IO) {
            val p = StreamProbe.probe(url, emptyMap(), "")
            val lic = license.ifEmpty { p.manifest?.licenseUrl.orEmpty() }
            // Reachability only (HEAD/GET); no licence request is forged or sent.
            val r: Boolean? = if (lic.startsWith("http")) try {
                Http.client().newCall(Request.Builder().url(lic).head().build()).execute().use { it.code < 500 }
            } catch (_: Exception) { false } else null
            p to r
        }
        val report = DrmCompatibility.evaluate(probe.manifest, declared, license, DeviceDrmProbe.info(), reachable)
        b.report.text = buildString {
            appendLine("${getString(R.string.stream)}: ${probe.type} ${if (probe.httpCode > 0) "(HTTP ${probe.httpCode})" else ""} ${probe.error}")
            probe.manifest?.let { appendLine("Manifest: encryption=${it.encryption.ifEmpty { "none" }} container=${it.container.ifEmpty { "-" }} codecs=${it.codecs.joinToString()}") }
            appendLine()
            report.checks.forEach { c ->
                val mark = when (c.status) { CheckStatus.OK -> "✔"; CheckStatus.WARN -> "⚠"; CheckStatus.FAIL -> "✖"; CheckStatus.INFO -> "ℹ" }
                appendLine("$mark ${c.title}: ${c.message}")
            }
            appendLine()
            append(getString(if (report.eligible) R.string.eligible else R.string.not_eligible))
        }
    }

    companion object {
        const val EXTRA_URL = "url"
        const val EXTRA_LICENSE = "license"
        const val EXTRA_SCHEME = "scheme"
    }
}
