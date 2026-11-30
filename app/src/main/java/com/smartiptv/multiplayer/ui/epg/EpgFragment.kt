package com.smartiptv.multiplayer.ui.epg

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.smartiptv.multiplayer.R
import com.smartiptv.multiplayer.ServiceLocator
import com.smartiptv.multiplayer.catchup.CatchupResolver
import com.smartiptv.multiplayer.data.db.ChannelEntity
import com.smartiptv.multiplayer.data.db.EpgProgramEntity
import com.smartiptv.multiplayer.data.db.SourceType
import com.smartiptv.multiplayer.databinding.FragmentEpgBinding
import com.smartiptv.multiplayer.ui.common.ChipAdapter
import com.smartiptv.multiplayer.ui.common.Fmt
import com.smartiptv.multiplayer.ui.common.Row
import com.smartiptv.multiplayer.ui.common.RowAdapter
import com.smartiptv.multiplayer.ui.common.onTextChangedDebounced
import com.smartiptv.multiplayer.ui.common.toast
import com.smartiptv.multiplayer.ui.common.visible
import com.smartiptv.multiplayer.ui.player.PlayerActivity
import com.smartiptv.multiplayer.work.Scheduler
import kotlinx.coroutines.launch
import java.util.Calendar

/** EPG guide: channels, day selector, programmes, search, reminders, catch-up (spec §9, §10). */
class EpgFragment : Fragment() {
    private var _b: FragmentEpgBinding? = null
    private val b get() = _b!!
    private var channel: ChannelEntity? = null
    private var dayOffset = 0
    private val days = (-3..6).toList()
    private lateinit var progAdapter: RowAdapter

    override fun onCreateView(i: LayoutInflater, c: ViewGroup?, s: Bundle?): View {
        _b = FragmentEpgBinding.inflate(i, c, false); return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val chAdapter = RowAdapter(onClick = { r -> channel = r.payload as ChannelEntity; loadDay() },
            onFocus = { r -> channel = r.payload as ChannelEntity; loadDay() })
        b.channels.layoutManager = LinearLayoutManager(requireContext())
        b.channels.adapter = chAdapter
        val dayAdapter = ChipAdapter { idx, _ -> dayOffset = days[idx]; loadDay() }
        b.days.layoutManager = LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
        b.days.adapter = dayAdapter
        dayAdapter.items = days.map { d ->
            when (d) { 0 -> getString(R.string.today); 1 -> getString(R.string.tomorrow); -1 -> getString(R.string.yesterday)
                else -> Fmt.day(System.currentTimeMillis() + d * 86_400_000L) }
        }
        dayAdapter.selected = days.indexOf(0)
        progAdapter = RowAdapter(onClick = { r -> programmeDialog(r.payload as EpgProgramEntity) })
        b.programs.layoutManager = LinearLayoutManager(requireContext())
        b.programs.adapter = progAdapter
        b.search.onTextChangedDebounced { q -> if (q.length >= 2) search(q) else loadDay() }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                ServiceLocator.content.channels("", "").collect { list ->
                    val withEpg = list.filter { it.epgChannelId.isNotEmpty() }
                    chAdapter.submitList(withEpg.map { Row(it.uid, it.name, it.groupTitle, it.logoUrl,
                        number = it.number.takeIf { n -> n > 0 }?.toString().orEmpty(), payload = it) })
                    if (channel == null) { channel = withEpg.firstOrNull(); loadDay() }
                }
            }
        }
    }

    private fun dayRange(): Pair<Long, Long> {
        val c = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            add(Calendar.DAY_OF_YEAR, dayOffset) }
        return c.timeInMillis to c.timeInMillis + 86_400_000L
    }

    private fun loadDay() {
        val ch = channel ?: run { progAdapter.submitList(emptyList()); b.empty.visible(true); return }
        viewLifecycleOwner.lifecycleScope.launch {
            val (from, to) = dayRange()
            val now = System.currentTimeMillis()
            val list = ServiceLocator.epg.day(ch.playlistId, ch.epgChannelId, from, to)
            progAdapter.submitList(list.map { p -> progRow(p, now, ch.name) })
            b.empty.visible(list.isEmpty())
        }
    }

    private fun search(q: String) {
        viewLifecycleOwner.lifecycleScope.launch {
            val now = System.currentTimeMillis()
            val list = ServiceLocator.epg.search(q)
            progAdapter.submitList(list.map { p -> progRow(p, now, p.xmltvId) })
            b.empty.visible(list.isEmpty())
        }
    }

    private fun progRow(p: EpgProgramEntity, now: Long, channelName: String) = Row(
        "p${p.id}", p.title, listOf(Fmt.day(p.startMs) + " " + Fmt.range(p.startMs, p.stopMs), channelName, p.category).filter { it.isNotBlank() }.joinToString(" · "),
        number = if (now in p.startMs until p.stopMs) "●" else "",
        badge = if (p.reminder) "⏰" else "", payload = p)

    private fun programmeDialog(p: EpgProgramEntity) {
        val ch = channel ?: return
        val now = System.currentTimeMillis()
        val ctx = requireContext()
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        if (now in p.startMs until p.stopMs) actions += getString(R.string.watch_live) to { PlayerActivity.channel(ctx, ch.uid) }
        if (p.stopMs <= now || now in p.startMs until p.stopMs) actions += getString(R.string.catchup) to { playCatchup(ch, p) }
        if (p.startMs > now) actions += getString(if (p.reminder) R.string.reminder_removed else R.string.remind_me) to { toggleReminder(p) }
        val builder = AlertDialog.Builder(ctx).setTitle(p.title)
            .setMessage("${Fmt.day(p.startMs)}  ${Fmt.range(p.startMs, p.stopMs)}\n${p.category}\n\n${p.description}".trim())
        actions.getOrNull(0)?.let { (t, a) -> builder.setPositiveButton(t) { _, _ -> a() } }
        actions.getOrNull(1)?.let { (t, a) -> builder.setNeutralButton(t) { _, _ -> a() } }
        builder.setNegativeButton(R.string.cancel, null).show()
    }

    private fun playCatchup(ch: ChannelEntity, p: EpgProgramEntity) {
        viewLifecycleOwner.lifecycleScope.launch {
            val pl = ServiceLocator.playlists.get(ch.playlistId)
            val xtream = if (pl?.sourceType == SourceType.XTREAM) ServiceLocator.xtreamPassword(pl.id)?.let {
                CatchupResolver.Xtream(pl.sourceUri, pl.xtreamUsername, it) } else null
            when (val r = CatchupResolver.resolve(ch.streamUrl, ch.catchupType, ch.catchupDays, ch.catchupSource, p.startMs, p.stopMs, xtream = xtream)) {
                is CatchupResolver.Result.Ok -> PlayerActivity.catchup(requireContext(), ch.uid, r.url, "${ch.name} · ${p.title}")
                is CatchupResolver.Result.Unavailable -> requireContext().toast(getString(R.string.catchup_unavailable, r.reason))
            }
        }
    }

    private fun toggleReminder(p: EpgProgramEntity) {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 7)
        }
        viewLifecycleOwner.lifecycleScope.launch {
            val on = !p.reminder
            ServiceLocator.db.epg().setReminder(p.id, on)
            if (on) Scheduler.remind(requireContext(), p.id, p.startMs) else Scheduler.cancelReminder(requireContext(), p.id)
            requireContext().toast(getString(if (on) R.string.reminder_set else R.string.reminder_removed))
            loadDay()
        }
    }

    override fun onDestroyView() { super.onDestroyView(); _b = null }
}
