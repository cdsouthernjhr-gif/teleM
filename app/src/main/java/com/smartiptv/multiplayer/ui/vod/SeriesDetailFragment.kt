package com.smartiptv.multiplayer.ui.vod

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.smartiptv.multiplayer.R
import com.smartiptv.multiplayer.ServiceLocator
import com.smartiptv.multiplayer.data.db.EpisodeEntity
import com.smartiptv.multiplayer.data.repo.ItemType
import com.smartiptv.multiplayer.databinding.FragmentSeriesDetailBinding
import com.smartiptv.multiplayer.ui.common.ChipAdapter
import com.smartiptv.multiplayer.ui.common.Fmt
import com.smartiptv.multiplayer.ui.common.Images
import com.smartiptv.multiplayer.ui.common.Row
import com.smartiptv.multiplayer.ui.common.RowAdapter
import com.smartiptv.multiplayer.ui.common.visible
import com.smartiptv.multiplayer.ui.player.PlayerActivity
import kotlinx.coroutines.launch

/** Series → seasons → episodes, with resume markers. */
class SeriesDetailFragment : Fragment() {
    private var _b: FragmentSeriesDetailBinding? = null
    private val b get() = _b!!
    private var episodes: List<EpisodeEntity> = emptyList()
    private var seasons: List<Int> = emptyList()
    private var seriesName = ""
    private lateinit var epAdapter: RowAdapter

    override fun onCreateView(i: LayoutInflater, c: ViewGroup?, s: Bundle?): View {
        _b = FragmentSeriesDetailBinding.inflate(i, c, false); return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val seasonAdapter = ChipAdapter { idx, _ -> showSeason(seasons[idx]) }
        b.seasons.layoutManager = LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
        b.seasons.adapter = seasonAdapter
        epAdapter = RowAdapter(onClick = { r -> PlayerActivity.episode(requireContext(), r.key, seriesName) })
        b.episodes.layoutManager = LinearLayoutManager(requireContext())
        b.episodes.adapter = epAdapter
        val uid = requireArguments().getString(ARG_UID)!!
        viewLifecycleOwner.lifecycleScope.launch {
            val s = ServiceLocator.content.seriesByUid(uid) ?: return@launch
            seriesName = s.name
            b.title.text = s.name
            b.meta.text = listOf(s.year, s.genre).filter { it.isNotBlank() }.joinToString(" · ")
            b.desc.text = s.description
            Images.load(b.poster, s.posterUrl, s.name)
            var fav = ServiceLocator.content.isFavorite(ItemType.SERIES, s.uid)
            b.btnFav.setText(if (fav) R.string.unfavorite else R.string.favorite)
            b.btnFav.setOnClickListener { viewLifecycleOwner.lifecycleScope.launch {
                fav = ServiceLocator.content.toggleFavorite(ItemType.SERIES, s.uid, s.name, s.posterUrl)
                b.btnFav.setText(if (fav) R.string.unfavorite else R.string.favorite)
            } }
            b.progress.visible(true)
            episodes = ServiceLocator.content.episodes(s)
            b.progress.visible(false)
            seasons = episodes.map { it.season }.distinct().sorted()
            seasonAdapter.items = seasons.map { getString(R.string.season_n, it) }
            b.empty.visible(episodes.isEmpty())
            seasons.firstOrNull()?.let(::showSeason)
            b.episodes.requestFocus()
        }
    }

    private fun showSeason(season: Int) {
        viewLifecycleOwner.lifecycleScope.launch {
            epAdapter.submitList(episodes.filter { it.season == season }.map { e ->
                val h = ServiceLocator.content.historyFor(ItemType.EPISODE, e.uid)
                Row(e.uid, "E${e.episode}  ${e.title}", e.description.take(160), e.posterUrl,
                    badge = if (h != null && h.positionMs > 0) "▶ ${Fmt.duration(h.positionMs)}" else "", payload = e)
            })
        }
    }

    override fun onDestroyView() { super.onDestroyView(); _b = null }

    companion object {
        private const val ARG_UID = "uid"
        fun newInstance(uid: String) = SeriesDetailFragment().apply { arguments = Bundle().apply { putString(ARG_UID, uid) } }
    }
}
