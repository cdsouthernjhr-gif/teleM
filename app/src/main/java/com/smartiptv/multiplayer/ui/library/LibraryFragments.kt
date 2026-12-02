package com.smartiptv.multiplayer.ui.library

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
import com.smartiptv.multiplayer.data.db.FavoriteEntity
import com.smartiptv.multiplayer.data.db.PlaybackHistoryEntity
import com.smartiptv.multiplayer.data.repo.ItemType
import com.smartiptv.multiplayer.databinding.FragmentListBinding
import com.smartiptv.multiplayer.ui.MainActivity
import com.smartiptv.multiplayer.ui.common.Fmt
import com.smartiptv.multiplayer.ui.common.Row
import com.smartiptv.multiplayer.ui.common.RowAdapter
import com.smartiptv.multiplayer.ui.common.toast
import com.smartiptv.multiplayer.ui.common.visible
import com.smartiptv.multiplayer.ui.player.PlayerActivity
import com.smartiptv.multiplayer.ui.vod.MoviesFragment
import com.smartiptv.multiplayer.ui.vod.SeriesDetailFragment
import kotlinx.coroutines.launch

/** Opens any favourite / history item in the right module. */
object LibraryNav {
    fun historyRow(h: PlaybackHistoryEntity) = Row("${h.itemType}|${h.itemKey}", h.title,
        if (h.durationMs > 0 && h.positionMs > 0) "${Fmt.duration(h.positionMs)} / ${Fmt.duration(h.durationMs)}" else Fmt.dateTime(h.playedAt),
        h.imageUrl, payload = h)

    fun open(f: Fragment, r: Row) {
        val (type, key) = r.key.split('|', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        val ctx = f.requireContext()
        f.viewLifecycleOwner.lifecycleScope.launch {
            val c = ServiceLocator.content
            when (type) {
                ItemType.CHANNEL -> if (c.channel(key) != null) PlayerActivity.channel(ctx, key) else ctx.toast(ctx.getString(R.string.empty))
                ItemType.MOVIE -> c.movie(key)?.let { MoviesFragment.showMovie(f, it) } ?: ctx.toast(ctx.getString(R.string.empty))
                ItemType.EPISODE -> if (c.episode(key) != null) PlayerActivity.episode(ctx, key, "") else ctx.toast(ctx.getString(R.string.empty))
                ItemType.SERIES -> (f.activity as? MainActivity)?.push(SeriesDetailFragment.newInstance(key))
                ItemType.RADIO -> c.radioByUid(key)?.let { st -> ServiceLocator.player.play(ServiceLocator.resolver.radio(st)) }
                    ?: ctx.toast(ctx.getString(R.string.empty))
            }
        }
    }
}

abstract class SimpleListFragment : Fragment() {
    private var _b: FragmentListBinding? = null
    protected val b get() = _b!!
    protected lateinit var adapter: RowAdapter
    abstract val titleRes: Int

    override fun onCreateView(i: LayoutInflater, c: ViewGroup?, s: Bundle?): View {
        _b = FragmentListBinding.inflate(i, c, false); return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        b.title.setText(titleRes)
        b.search.visible(false)
        b.chips.visible(false)
        adapter = RowAdapter(onClick = { LibraryNav.open(this, it) }, onLongClick = ::onLong)
        b.list.layoutManager = LinearLayoutManager(requireContext())
        b.list.adapter = adapter
    }

    open fun onLong(r: Row) {}
    protected fun show(rows: List<Row>) { adapter.submitList(rows); b.empty.visible(rows.isEmpty()) }
    override fun onDestroyView() { super.onDestroyView(); _b = null }
}

class FavoritesFragment : SimpleListFragment() {
    override val titleRes = R.string.nav_favorites
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                kotlinx.coroutines.flow.combine(ServiceLocator.content.favorites(), ServiceLocator.health.statuses()) { l, h -> l to h }
                    .collect { (list, health) ->
                        show(list.map { Row("${it.itemType}|${it.itemKey}", it.title, it.itemType.lowercase(), it.imageUrl, payload = it,
                            health = health[it.itemKey]) })
                    }
            }
        }
    }

    /** Long press removes a favourite. */
    override fun onLong(r: Row) {
        val f = r.payload as FavoriteEntity
        viewLifecycleOwner.lifecycleScope.launch { ServiceLocator.content.toggleFavorite(f.itemType, f.itemKey, f.title, f.imageUrl) }
    }
}

class RecentFragment : SimpleListFragment() {
    override val titleRes = R.string.nav_recent
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        b.action.setText(R.string.clear_history)
        b.action.visible(true)
        b.action.setOnClickListener { viewLifecycleOwner.lifecycleScope.launch { ServiceLocator.content.clearHistory() } }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                ServiceLocator.content.history(200).collect { show(it.map(LibraryNav::historyRow)) }
            }
        }
    }
}
