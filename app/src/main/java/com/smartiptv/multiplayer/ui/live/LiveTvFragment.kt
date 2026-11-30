package com.smartiptv.multiplayer.ui.live

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.smartiptv.multiplayer.R
import com.smartiptv.multiplayer.ServiceLocator
import com.smartiptv.multiplayer.data.db.ChannelEntity
import com.smartiptv.multiplayer.data.repo.ItemType
import com.smartiptv.multiplayer.databinding.FragmentLiveBinding
import com.smartiptv.multiplayer.player.PlaybackState
import com.smartiptv.multiplayer.player.PlayerManager
import com.smartiptv.multiplayer.ui.common.ChipAdapter
import com.smartiptv.multiplayer.ui.common.Fmt
import com.smartiptv.multiplayer.ui.common.Row
import com.smartiptv.multiplayer.ui.common.RowAdapter
import com.smartiptv.multiplayer.ui.common.onTextChangedDebounced
import com.smartiptv.multiplayer.ui.common.toast
import com.smartiptv.multiplayer.ui.common.visible
import com.smartiptv.multiplayer.ui.player.PlayerActivity
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch

/** Live TV: categories (left), channels (centre), preview + Now/Next (right). */
class LiveTvFragment : Fragment(), PlayerManager.Listener {
    private var _b: FragmentLiveBinding? = null
    private val b get() = _b!!
    private val content get() = ServiceLocator.content
    private val pm get() = ServiceLocator.player
    private val group = MutableStateFlow("")
    private val query = MutableStateFlow("")
    private var channels: List<ChannelEntity> = emptyList()
    private var selected: ChannelEntity? = null
    private var goingFullscreen = false
    private var epgJob: Job? = null
    private lateinit var chAdapter: RowAdapter
    private lateinit var catAdapter: ChipAdapter

    override fun onCreateView(i: LayoutInflater, c: ViewGroup?, s: Bundle?): View {
        _b = FragmentLiveBinding.inflate(i, c, false); return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val portrait = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT
        catAdapter = ChipAdapter { _, name -> group.value = if (name == getString(R.string.all)) "" else name }
        b.categories.layoutManager = LinearLayoutManager(requireContext(), if (portrait) LinearLayoutManager.HORIZONTAL else LinearLayoutManager.VERTICAL, false)
        b.categories.adapter = catAdapter
        chAdapter = RowAdapter(onClick = { r -> onChannelClick(r.payload as ChannelEntity) },
            onFocus = { r -> showInfo(r.payload as ChannelEntity) })
        b.channels.layoutManager = LinearLayoutManager(requireContext())
        b.channels.adapter = chAdapter
        b.search.onTextChangedDebounced { query.value = it }
        b.btnFullscreen.setOnClickListener { selected?.let(::openFullscreen) }
        b.btnFav.setOnClickListener {
            val ch = selected ?: return@setOnClickListener
            viewLifecycleOwner.lifecycleScope.launch {
                val on = content.toggleFavorite(ItemType.CHANNEL, ch.uid, ch.name, ch.logoUrl)
                b.btnFav.setText(if (on) R.string.unfavorite else R.string.favorite)
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    content.categories("LIVE").collect { cats ->
                        catAdapter.items = listOf(getString(R.string.all)) + cats
                    }
                }
                launch {
                    combine(group, query) { g, q -> g to q }.flatMapLatest { (g, q) -> content.channels(g, q) }.collect { list ->
                        channels = list
                        chAdapter.submitList(list.map { Row(it.uid, it.name, it.groupTitle, it.logoUrl,
                            number = it.number.takeIf { n -> n > 0 }?.toString().orEmpty(),
                            badge = if (it.catchupType.isNotEmpty()) "⟲" else if (it.drmScheme != "NONE") "DRM" else "", payload = it) })
                        b.empty.visible(list.isEmpty())
                        if (selected == null && list.isNotEmpty()) showInfo(list.first())
                    }
                }
            }
        }
    }

    private fun showInfo(ch: ChannelEntity) {
        if (selected?.uid == ch.uid && b.chTitle.text.isNotEmpty()) return
        selected = ch
        b.chTitle.text = listOfNotNull(ch.number.takeIf { it > 0 }?.toString(), ch.name).joinToString("  ")
        epgJob?.cancel()
        epgJob = viewLifecycleOwner.lifecycleScope.launch {
            val np = ServiceLocator.epg.nowNext(ch.playlistId, ch.epgChannelId)
            val now = np.getOrNull(0)
            b.now.text = now?.let { "${getString(R.string.now)}: ${it.title}  ${Fmt.range(it.startMs, it.stopMs)}" } ?: getString(R.string.no_epg)
            b.nowDesc.text = now?.description.orEmpty()
            b.next.text = np.getOrNull(1)?.let { "${getString(R.string.next)}: ${it.title}  ${Fmt.time(it.startMs)}" }.orEmpty()
            b.btnFav.setText(if (content.isFavorite(ItemType.CHANNEL, ch.uid)) R.string.unfavorite else R.string.favorite)
        }
    }

    /** First press plays in the preview; pressing the playing channel goes full screen. */
    private fun onChannelClick(ch: ChannelEntity) {
        showInfo(ch)
        chAdapter.selectedKey = ch.uid
        if (pm.current?.key == ch.uid && pm.state !is PlaybackState.Failed) { openFullscreen(ch); return }
        if (!ServiceLocator.settings.autoPlay) { openFullscreen(ch); return }
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                pm.play(ServiceLocator.resolver.channel(ch))
                content.recordHistory(ItemType.CHANNEL, ch.uid, ch.name, ch.logoUrl, 0, 0)
            } catch (e: Exception) { requireContext().toast(e.message ?: "Error") }
        }
    }

    private fun openFullscreen(ch: ChannelEntity) {
        goingFullscreen = true
        PlayerActivity.channel(requireContext(), ch.uid, group.value, query.value)
    }

    override fun onState(state: PlaybackState) {
        val s = _b ?: return
        when (state) {
            is PlaybackState.Failed -> { s.previewStatus.text = state.message; s.previewStatus.visible(true) }
            is PlaybackState.Retrying -> { s.previewStatus.text = getString(R.string.retrying, state.attempt, state.max); s.previewStatus.visible(true) }
            else -> s.previewStatus.visible(false)
        }
    }

    override fun onStart() {
        super.onStart()
        goingFullscreen = false
        b.preview.player = pm.player
        pm.addListener(this)
        pm.current?.let { chAdapter.selectedKey = it.key }
    }

    override fun onStop() {
        super.onStop()
        pm.removeListener(this)
        b.preview.player = null
        // Free the decoder when leaving Live TV (but keep it for the full-screen hand-off).
        if (!goingFullscreen && pm.current?.itemType == ItemType.CHANNEL) pm.stop()
    }

    override fun onDestroyView() { super.onDestroyView(); _b = null }
}
