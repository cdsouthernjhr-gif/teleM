package com.smartiptv.multiplayer.ui.home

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
import com.smartiptv.multiplayer.databinding.FragmentHomeBinding
import com.smartiptv.multiplayer.ui.MainActivity
import com.smartiptv.multiplayer.ui.common.Fmt
import com.smartiptv.multiplayer.ui.common.Row
import com.smartiptv.multiplayer.ui.common.RowAdapter
import com.smartiptv.multiplayer.ui.common.visible
import com.smartiptv.multiplayer.ui.library.LibraryNav
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class HomeFragment : Fragment() {
    private var _b: FragmentHomeBinding? = null
    private val b get() = _b!!

    override fun onCreateView(i: LayoutInflater, c: ViewGroup?, s: Bundle?): View {
        _b = FragmentHomeBinding.inflate(i, c, false); return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val main = activity as MainActivity
        b.btnLive.setOnClickListener { main.open("live") }
        b.btnPlaylists.setOnClickListener { main.open("playlists") }
        val cont = RowAdapter(onClick = { LibraryNav.open(this, it) }, layout = R.layout.item_poster)
        val favs = RowAdapter(onClick = { LibraryNav.open(this, it) }, layout = R.layout.item_poster)
        b.continueList.layoutManager = LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
        b.continueList.adapter = cont
        b.favList.layoutManager = LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
        b.favList.adapter = favs
        b.btnLive.requestFocus()
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { while (true) { b.clock.text = Fmt.time(System.currentTimeMillis()); delay(20_000) } }
                launch {
                    ServiceLocator.content.history(30).collect { h ->
                        val rows = h.map { LibraryNav.historyRow(it) }
                        cont.submitList(rows)
                        b.continueEmpty.visible(rows.isEmpty())
                        val last = h.firstOrNull { it.itemType == "CHANNEL" }
                        b.btnLast.visible(last != null)
                        last?.let { l -> b.btnLast.text = l.title; b.btnLast.setOnClickListener { LibraryNav.open(this@HomeFragment, LibraryNav.historyRow(l)) } }
                    }
                }
                launch {
                    ServiceLocator.content.favorites().collect { f ->
                        favs.submitList(f.map { Row("${it.itemType}|${it.itemKey}", it.title, it.itemType.lowercase(), it.imageUrl, payload = it) })
                        b.favEmpty.visible(f.isEmpty())
                    }
                }
                launch {
                    ServiceLocator.playlists.observe().collect { list ->
                        b.playlistSummary.text = if (list.isEmpty()) getString(R.string.no_playlists) else list.joinToString("\n") { p ->
                            val status = if (!p.enabled) getString(R.string.disabled) else p.lastStatus
                            "• ${p.name} — $status — " + getString(R.string.counts, p.channelCount, p.movieCount, p.seriesCount, p.radioCount)
                        }
                    }
                }
            }
        }
    }

    override fun onDestroyView() { super.onDestroyView(); _b = null }
}
