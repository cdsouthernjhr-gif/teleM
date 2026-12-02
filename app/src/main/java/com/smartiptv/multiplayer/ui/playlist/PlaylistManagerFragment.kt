package com.smartiptv.multiplayer.ui.playlist

import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.smartiptv.multiplayer.R
import com.smartiptv.multiplayer.ServiceLocator
import com.smartiptv.multiplayer.core.UrlSafety
import com.smartiptv.multiplayer.data.db.PlaylistEntity
import com.smartiptv.multiplayer.data.db.SourceType
import com.smartiptv.multiplayer.data.repo.ImportResult
import com.smartiptv.multiplayer.databinding.DialogAddPlaylistBinding
import com.smartiptv.multiplayer.databinding.FragmentPlaylistsBinding
import com.smartiptv.multiplayer.databinding.ItemPlaylistBinding
import com.smartiptv.multiplayer.ui.common.Fmt
import com.smartiptv.multiplayer.ui.common.toast
import com.smartiptv.multiplayer.ui.common.visible
import kotlinx.coroutines.launch
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.smartiptv.multiplayer.health.HealthStatus
import com.smartiptv.multiplayer.work.HealthCheckWorker
import com.smartiptv.multiplayer.work.Scheduler

/** Multi-playlist manager (spec §5). */
class PlaylistManagerFragment : Fragment() {
    private var _b: FragmentPlaylistsBinding? = null
    private val b get() = _b!!
    private val repo get() = ServiceLocator.playlists
    private val adapter = Adapter()
    private var pickTarget: ((Uri) -> Unit)? = null
    private var healthRunning = false
    private var lastShownHealth: java.util.UUID? = null

    private val openDoc = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { pickTarget?.invoke(it) } }
    private val createDoc = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri -> uri?.let(::writeExport) }
    private val openConfig = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(::readImport) }

    override fun onCreateView(i: LayoutInflater, c: ViewGroup?, s: Bundle?): View {
        _b = FragmentPlaylistsBinding.inflate(i, c, false); return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        b.list.layoutManager = LinearLayoutManager(requireContext())
        b.list.adapter = adapter
        b.btnAdd.setOnClickListener { showEditor(null) }
        b.btnRefreshAll.setOnClickListener { run(getString(R.string.refresh_all)) {
            repo.all().filter { it.enabled }.map { repo.refresh(it.id).message }.joinToString("\n")
        } }
        b.btnCheckAll.setOnClickListener {
            if (healthRunning) { Scheduler.cancelHealth(requireContext()); return@setOnClickListener }
            Scheduler.checkHealth(requireContext(), 0)
            status(getString(R.string.health_checking))
        }
        b.btnExport.setOnClickListener { createDoc.launch("smart-iptv-config.json") }
        b.btnImport.setOnClickListener { openConfig.launch(arrayOf("application/json", "text/*", "*/*")) }
        b.btnAdd.requestFocus()
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { repo.observe().collect { adapter.items = it } }
                launch { ServiceLocator.health.counts().collect { adapter.counts = it } }
                launch {
                    WorkManager.getInstance(requireContext()).getWorkInfosForUniqueWorkFlow(Scheduler.HEALTH_WORK).collect { infos ->
                        val running = infos.firstOrNull { it.state == WorkInfo.State.RUNNING }
                        val queued = infos.any { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED }
                        healthRunning = running != null || queued
                        _b?.btnCheckAll?.setText(if (healthRunning) R.string.stop_check else R.string.check_all)
                        if (running != null) {
                            val pr = running.progress
                            val total = pr.getInt(HealthCheckWorker.KEY_TOTAL, 0)
                            status(if (total == 0) getString(R.string.health_checking)
                                else getString(R.string.health_progress, pr.getInt(HealthCheckWorker.KEY_DONE, 0), total, pr.getInt(HealthCheckWorker.KEY_ONLINE, 0)))
                        } else if (!queued) infos.lastOrNull { it.state == WorkInfo.State.SUCCEEDED }?.outputData?.let { out ->
                            val total = out.getInt(HealthCheckWorker.KEY_TOTAL, 0)
                            if (total > 0 && lastShownHealth != infos.last().id) {
                                lastShownHealth = infos.last().id
                                status(getString(R.string.health_done, out.getInt(HealthCheckWorker.KEY_ONLINE, 0), total))
                            }
                        }
                    }
                }
            }
        }
    }

    private fun status(msg: String) { _b?.status?.apply { text = msg; visible(msg.isNotEmpty()) } }

    /** Runs a long operation off the UI thread and reports the result. */
    private fun run(label: String, block: suspend () -> String) {
        status("$label: ${getString(R.string.working)}")
        viewLifecycleOwner.lifecycleScope.launch {
            val msg = try { block() } catch (e: Exception) { getString(R.string.error_prefix, e.message ?: e.javaClass.simpleName) }
            status(msg)
        }
    }

    private fun summary(r: ImportResult) = if (r.ok) r.message else getString(R.string.error_prefix, r.message)

    // ---- Add / edit dialog ------------------------------------------------------------

    private fun showEditor(existing: PlaylistEntity?) {
        val d = DialogAddPlaylistBinding.inflate(layoutInflater)
        var pickedFile: Uri? = null
        var pickedEpg: Uri? = null
        fun mode() = when (d.source.checkedRadioButtonId) {
            R.id.src_file -> SourceType.FILE; R.id.src_text -> SourceType.TEXT; R.id.src_xtream -> SourceType.XTREAM; else -> SourceType.URL
        }
        fun refreshFields() {
            val m = mode()
            d.fUrl.visible(m == SourceType.URL)
            d.btnPick.visible(m == SourceType.FILE); d.picked.visible(m == SourceType.FILE && pickedFile != null)
            d.fText.visible(m == SourceType.TEXT)
            d.fServer.visible(m == SourceType.XTREAM); d.fUser.visible(m == SourceType.XTREAM); d.fPass.visible(m == SourceType.XTREAM)
            d.fEpg.visible(m != SourceType.XTREAM); d.btnPickEpg.visible(m != SourceType.XTREAM)
            d.note.text = getString(R.string.authorized_note) + if (m == SourceType.XTREAM) "\n" + getString(R.string.password_secure) else ""
        }
        d.source.setOnCheckedChangeListener { _, _ -> refreshFields() }
        d.btnPick.setOnClickListener {
            pickTarget = { uri -> pickedFile = uri; d.picked.text = uri.lastPathSegment; d.picked.visible(true) }
            openDoc.launch(arrayOf("*/*"))
        }
        d.btnPickEpg.setOnClickListener {
            pickTarget = { uri ->
                pickedEpg = uri
                try { requireContext().contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
                d.fEpg.setText(uri.toString())
            }
            openDoc.launch(arrayOf("*/*"))
        }
        if (existing != null) {
            d.source.visible(false)
            d.fName.setText(existing.name)
            d.fUrl.setText(existing.sourceUri)
            d.fServer.setText(existing.sourceUri)
            d.fUser.setText(existing.xtreamUsername)
            d.fEpg.setText(existing.epgUrl.takeUnless { it.startsWith("xtream-epg") })
            d.fUa.setText(existing.userAgent)
            d.fHours.setText(existing.autoRefreshHours.toString())
            when (existing.sourceType) {
                SourceType.XTREAM -> d.srcXtream.isChecked = true
                SourceType.FILE -> d.srcFile.isChecked = true
                SourceType.TEXT -> d.srcText.isChecked = true
                else -> d.srcUrl.isChecked = true
            }
            if (existing.sourceType == SourceType.TEXT || existing.sourceType == SourceType.FILE) d.fUrl.visible(false)
        }
        refreshFields()
        val dlg = AlertDialog.Builder(requireContext())
            .setTitle(if (existing == null) R.string.add_playlist else R.string.edit)
            .setView(d.root)
            .setPositiveButton(R.string.save, null)
            .setNegativeButton(R.string.cancel, null)
            .apply { if (existing != null && existing.sourceType != SourceType.BUILTIN) setNeutralButton(R.string.delete, null) }
            .create()
        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_NEUTRAL)?.apply {
                setTextColor(requireContext().getColor(R.color.error))
                setOnClickListener { existing?.let { p -> confirmDelete(p) { dlg.dismiss() } } }
            }
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val name = d.fName.text.toString()
                val epg = d.fEpg.text.toString().trim()
                val ua = d.fUa.text.toString()
                val hours = d.fHours.text.toString().toIntOrNull() ?: 24
                if (existing != null) {
                    val url = if (existing.sourceType == SourceType.XTREAM) d.fServer.text.toString() else d.fUrl.text.toString()
                    if ((existing.sourceType == SourceType.URL || existing.sourceType == SourceType.XTREAM || existing.sourceType == SourceType.BUILTIN) &&
                        UrlSafety.problem(url.trim().let { if (existing.sourceType == SourceType.XTREAM && !it.contains("://")) "http://$it" else it }) != null) {
                        requireContext().toast(getString(R.string.error_prefix, "URL")); return@setOnClickListener
                    }
                    dlg.dismiss()
                    run(existing.name) {
                        repo.update(existing.copy(name = name, sourceUri = url.trim().ifEmpty { existing.sourceUri },
                            xtreamUsername = d.fUser.text.toString().trim(), epgUrl = if (existing.sourceType == SourceType.XTREAM) "xtream-epg://auto" else epg,
                            userAgent = ua, autoRefreshHours = hours,
                            lastStatus = if (existing.lastStatus == "NEEDS_PASSWORD" && d.fPass.text.isNotEmpty()) "NEVER" else existing.lastStatus),
                            d.fPass.text.toString().ifEmpty { null })
                        summary(repo.refresh(existing.id))
                    }
                    return@setOnClickListener
                }
                when (mode()) {
                    SourceType.URL -> {
                        val url = d.fUrl.text.toString().trim()
                        UrlSafety.problem(url)?.let { requireContext().toast(getString(R.string.error_prefix, it)); return@setOnClickListener }
                        if (!UrlSafety.isHttps(url)) requireContext().toast(getString(R.string.http_warning))
                        dlg.dismiss(); run(name.ifEmpty { url }) { summary(repo.addUrl(name, url, epg, ua, hours).second) }
                    }
                    SourceType.FILE -> {
                        val f = pickedFile ?: run { requireContext().toast(getString(R.string.choose_file)); return@setOnClickListener }
                        dlg.dismiss(); run(name.ifEmpty { f.lastPathSegment.orEmpty() }) {
                            val (id, r) = repo.addFile(name, f)
                            if (epg.isNotEmpty() && id > 0) repo.get(id)?.let { repo.update(it.copy(epgUrl = epg)) }
                            summary(r)
                        }
                    }
                    SourceType.TEXT -> {
                        val text = d.fText.text.toString()
                        if (text.isBlank()) { requireContext().toast(getString(R.string.f_text)); return@setOnClickListener }
                        dlg.dismiss(); run(name.ifEmpty { "Text" }) {
                            val (id, r) = repo.addText(name, text)
                            if (epg.isNotEmpty() && id > 0) repo.get(id)?.let { repo.update(it.copy(epgUrl = epg)) }
                            summary(r)
                        }
                    }
                    SourceType.XTREAM -> {
                        val server = d.fServer.text.toString(); val user = d.fUser.text.toString(); val pass = d.fPass.text.toString()
                        if (server.isBlank() || user.isBlank() || pass.isEmpty()) { requireContext().toast(getString(R.string.src_xtream)); return@setOnClickListener }
                        dlg.dismiss(); run(name.ifEmpty { server }) { summary(repo.addXtream(name, server, user, pass).second) }
                    }
                }
                @Suppress("UNUSED_VARIABLE") val unused = pickedEpg
            }
        }
        dlg.show()
    }

    // ---- Export / import ------------------------------------------------------------

    private fun writeExport(uri: Uri) = run(getString(R.string.export_config)) {
        val prefs = PreferenceManager.getDefaultSharedPreferences(requireContext()).all
            .filterValues { it is String || it is Boolean }.mapValues { it.value.toString() }
        val json = repo.exportConfig(prefs)
        requireContext().contentResolver.openOutputStream(uri)?.use { it.write(json.toByteArray()) }
        getString(R.string.exported)
    }

    private fun readImport(uri: Uri) = run(getString(R.string.import_config)) {
        val text = requireContext().contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: return@run "?"
        val (n, settings) = repo.importConfig(text)
        val ed = PreferenceManager.getDefaultSharedPreferences(requireContext()).edit()
        settings.forEach { (k, v) -> if (v == "true" || v == "false") ed.putBoolean(k, v.toBoolean()) else ed.putString(k, v) }
        ed.apply()
        repo.all().filter { it.lastStatus == "NEVER" && it.enabled }.forEach { repo.refresh(it.id) }
        getString(R.string.imported_n, n)
    }

    // ---- List -------------------------------------------------------------------------

    private inner class Adapter : RecyclerView.Adapter<Adapter.VH>() {
        var items: List<PlaylistEntity> = emptyList()
            set(v) { field = v; notifyDataSetChanged() }
        var counts: Map<Long, Map<HealthStatus, Int>> = emptyMap()
            set(v) { field = v; notifyDataSetChanged() }

        inner class VH(val v: ItemPlaylistBinding) : RecyclerView.ViewHolder(v.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = VH(ItemPlaylistBinding.inflate(layoutInflater, parent, false))
        override fun getItemCount() = items.size

        override fun onBindViewHolder(h: VH, position: Int) {
            val p = items[position]
            val v = h.v
            v.name.text = p.name
            val (label, color) = when {
                !p.enabled -> getString(R.string.disabled) to R.color.text_dim
                p.lastStatus == "OK" -> getString(R.string.status_ok) to R.color.ok
                p.lastStatus == "ERROR" -> getString(R.string.status_error) to R.color.error
                p.lastStatus == "EMPTY" -> getString(R.string.status_empty) to R.color.warn
                p.lastStatus == "NEEDS_PASSWORD" -> getString(R.string.status_needs_password) to R.color.warn
                else -> getString(R.string.status_never) to R.color.text_dim
            }
            v.status.text = label
            v.status.setTextColor(requireContext().getColor(color))
            v.source.text = "${p.sourceType} · " + when (p.sourceType) {
                SourceType.XTREAM -> "${p.sourceUri} (${p.xtreamUsername})"
                SourceType.TEXT -> getString(R.string.src_text)
                else -> UrlSafety.redact(p.sourceUri)
            } + if (p.sourceUri.startsWith("http://")) "  ⚠ http" else ""
            v.counts.text = getString(R.string.counts, p.channelCount, p.movieCount, p.seriesCount, p.radioCount) + "  ·  " +
                getString(R.string.last_refresh, if (p.lastRefresh > 0) Fmt.dateTime(p.lastRefresh) else getString(R.string.never)) +
                if (p.autoRefreshHours > 0) "  ·  ⟳ ${p.autoRefreshHours}h" else ""
            v.message.text = p.lastMessage
            val c = counts[p.id].orEmpty()
            val online = c[HealthStatus.ONLINE] ?: 0
            val offline = c[HealthStatus.OFFLINE] ?: 0
            val other = c.values.sum() - online - offline
            val notChecked = (p.channelCount + p.radioCount - c.values.sum()).coerceAtLeast(0)
            v.health.visible(p.channelCount + p.radioCount > 0)
            v.health.text = android.text.SpannableString(getString(R.string.health_summary, online, offline, other, notChecked)).apply {
                val t = toString()
                fun paint(nth: Int, color: Int) {
                    var i = -1; repeat(nth + 1) { i = t.indexOf('●', i + 1) }
                    if (i >= 0) setSpan(android.text.style.ForegroundColorSpan(requireContext().getColor(color)), i, i + 1, 0)
                }
                paint(0, R.color.ok); paint(1, R.color.error); paint(2, R.color.warn)
            }
            v.btnCheck.visible(p.enabled && p.channelCount + p.radioCount > 0)
            v.btnCheck.setOnClickListener {
                Scheduler.checkHealth(requireContext(), p.id)
                status("${p.name}: ${getString(R.string.health_checking)}")
            }
            v.btnToggle.setText(if (p.enabled) R.string.disable else R.string.enable)
            v.btnRefresh.setOnClickListener { run(p.name) { summary(repo.refresh(p.id)) } }
            v.btnEpg.visible(p.epgUrl.isNotBlank())
            v.btnEpg.setOnClickListener { run(p.name) { ServiceLocator.epg.refresh(p).message } }
            v.btnEdit.setOnClickListener { showEditor(p) }
            v.btnToggle.setOnClickListener { viewLifecycleOwner.lifecycleScope.launch { repo.setEnabled(p.id, !p.enabled) } }
            // Every playlist the user added can be deleted; the built-in list can only be disabled.
            v.btnDelete.visible(p.sourceType != SourceType.BUILTIN)
            v.btnDelete.setOnClickListener { confirmDelete(p) }
            v.root.setOnLongClickListener { if (p.sourceType != SourceType.BUILTIN) confirmDelete(p); p.sourceType != SourceType.BUILTIN }
        }
    }

    private fun confirmDelete(p: PlaylistEntity, after: () -> Unit = {}) {
        if (p.sourceType == SourceType.BUILTIN) { requireContext().toast(getString(R.string.builtin_disable_only)); return }
        AlertDialog.Builder(requireContext()).setMessage(getString(R.string.confirm_delete, p.name))
            .setPositiveButton(R.string.delete) { _, _ ->
                after()
                viewLifecycleOwner.lifecycleScope.launch {
                    repo.delete(p.id)
                    requireContext().toast(getString(R.string.deleted, p.name))
                }
            }
            .setNegativeButton(R.string.cancel, null).show()
    }

    override fun onDestroyView() { super.onDestroyView(); _b = null }

    @Suppress("unused") private fun TextView.clear() { text = "" }
}
