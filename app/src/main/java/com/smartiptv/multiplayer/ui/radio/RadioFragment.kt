package com.smartiptv.multiplayer.ui.radio

import android.content.ComponentName
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.common.util.concurrent.ListenableFuture
import com.smartiptv.multiplayer.R
import com.smartiptv.multiplayer.ServiceLocator
import com.smartiptv.multiplayer.data.db.RadioStationEntity
import com.smartiptv.multiplayer.data.repo.ItemType
import com.smartiptv.multiplayer.databinding.FragmentListBinding
import com.smartiptv.multiplayer.player.PlaybackService
import com.smartiptv.multiplayer.ui.common.ChipAdapter
import com.smartiptv.multiplayer.ui.common.Row
import com.smartiptv.multiplayer.health.HealthStatus
import com.smartiptv.multiplayer.ui.common.RowAdapter
import com.smartiptv.multiplayer.ui.common.onTextChangedDebounced
import com.smartiptv.multiplayer.ui.common.toast
import com.smartiptv.multiplayer.ui.common.visible
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch

/** Internet radio: categories, favourites (long press), background playback + media notification. */
class RadioFragment : Fragment() {
    private var _b: FragmentListBinding? = null
    private val b get() = _b!!
    private val cat = MutableStateFlow("")
    private val q = MutableStateFlow("")
    private var controller: ListenableFuture<MediaController>? = null

    override fun onCreateView(i: LayoutInflater, c: ViewGroup?, s: Bundle?): View {
        _b = FragmentListBinding.inflate(i, c, false); return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        b.title.setText(R.string.nav_radio)
        val chips = ChipAdapter { _, n -> cat.value = if (n == getString(R.string.all)) "" else n }
        b.chips.layoutManager = LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
        b.chips.adapter = chips
        val adapter = RowAdapter(onClick = { play(it.payload as RadioStationEntity) }, onLongClick = { r ->
            val st = r.payload as RadioStationEntity
            viewLifecycleOwner.lifecycleScope.launch {
                val on = ServiceLocator.content.toggleFavorite(ItemType.RADIO, st.uid, st.name, st.logoUrl)
                requireContext().toast(getString(if (on) R.string.favorite else R.string.unfavorite))
            }
        })
        b.list.layoutManager = LinearLayoutManager(requireContext())
        b.list.adapter = adapter
        b.search.onTextChangedDebounced { q.value = it }
        b.action.setText(R.string.stop)
        b.action.setOnClickListener { ServiceLocator.player.stop(); b.action.visible(false) }
        b.action.visible(ServiceLocator.player.current?.itemType == ItemType.RADIO)
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { ServiceLocator.content.categories("RADIO").collect { chips.items = listOf(getString(R.string.all)) + it } }
                launch {
                    val hideOffline = ServiceLocator.settings.hideOffline
                    combine(combine(cat, q) { a, b -> a to b }.flatMapLatest { (a, b2) -> ServiceLocator.content.radio(a, b2) },
                        ServiceLocator.health.statuses()) { all, health -> all to health }.collect { (all, health) ->
                        val list = if (hideOffline) all.filter { health[it.uid] != HealthStatus.OFFLINE } else all
                        adapter.submitList(list.map { Row(it.uid, it.name, it.category, it.logoUrl, payload = it, health = health[it.uid]) })
                        b.empty.visible(list.isEmpty())
                    }
                }
            }
        }
    }

    private fun play(st: RadioStationEntity) {
        // Connecting a MediaController starts PlaybackService, which keeps audio
        // playing in the background with a media notification.
        if (controller == null) {
            controller = MediaController.Builder(requireContext(),
                SessionToken(requireContext(), ComponentName(requireContext(), PlaybackService::class.java))).buildAsync()
        }
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                ServiceLocator.player.play(ServiceLocator.resolver.radio(st))
                ServiceLocator.content.recordHistory(ItemType.RADIO, st.uid, st.name, st.logoUrl, 0, 0)
                b.action.text = "${getString(R.string.stop)} · ${st.name}"
                b.action.visible(true)
            } catch (e: Exception) { requireContext().toast(e.message ?: "Error") }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        controller?.let { MediaController.releaseFuture(it) }
        controller = null
        _b = null
    }
}
