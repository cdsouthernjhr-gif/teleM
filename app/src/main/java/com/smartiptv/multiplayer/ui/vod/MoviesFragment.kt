package com.smartiptv.multiplayer.ui.vod

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.smartiptv.multiplayer.R
import com.smartiptv.multiplayer.ServiceLocator
import com.smartiptv.multiplayer.data.db.MovieEntity
import com.smartiptv.multiplayer.data.db.SeriesEntity
import com.smartiptv.multiplayer.data.repo.ItemType
import com.smartiptv.multiplayer.databinding.FragmentListBinding
import com.smartiptv.multiplayer.ui.MainActivity
import com.smartiptv.multiplayer.ui.common.ChipAdapter
import com.smartiptv.multiplayer.ui.common.Fmt
import com.smartiptv.multiplayer.ui.common.Row
import com.smartiptv.multiplayer.ui.common.RowAdapter
import com.smartiptv.multiplayer.ui.common.onTextChangedDebounced
import com.smartiptv.multiplayer.ui.common.toast
import com.smartiptv.multiplayer.ui.common.visible
import com.smartiptv.multiplayer.ui.player.PlayerActivity
import kotlinx.coroutines.launch

/** Poster grid with categories, search and paging (shared by Movies and Series). */
abstract class PosterGridFragment : Fragment() {
    private var _b: FragmentListBinding? = null
    protected val b get() = _b!!
    protected var category = ""
    protected var query = ""
    private var page = 0
    private var loading = false
    private var endReached = false
    private val items = mutableListOf<Row>()
    protected lateinit var adapter: RowAdapter

    abstract val titleRes: Int
    abstract val categoryKind: String
    abstract suspend fun loadPage(page: Int): List<Row>
    abstract fun onOpen(r: Row)

    override fun onCreateView(i: LayoutInflater, c: ViewGroup?, s: Bundle?): View {
        _b = FragmentListBinding.inflate(i, c, false); return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        b.title.setText(titleRes)
        val chips = ChipAdapter { _, name -> category = if (name == getString(R.string.all)) "" else name; reload() }
        b.chips.layoutManager = LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
        b.chips.adapter = chips
        adapter = RowAdapter(onClick = ::onOpen, layout = R.layout.item_poster)
        val span = (resources.displayMetrics.widthPixels / resources.displayMetrics.density / 160).toInt().coerceIn(2, 8)
        val glm = GridLayoutManager(requireContext(), span)
        b.list.layoutManager = glm
        b.list.adapter = adapter
        b.list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                if (glm.findLastVisibleItemPosition() > items.size - span * 3) loadMore()
            }
        })
        b.search.onTextChangedDebounced { query = it; reload() }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                ServiceLocator.content.categories(categoryKind).collect { chips.items = listOf(getString(R.string.all)) + it }
            }
        }
        reload()
    }

    protected fun reload() { page = 0; endReached = false; items.clear(); adapter.submitList(emptyList()); loadMore() }

    /** Database pagination: 60 items per page, loaded as the user scrolls. */
    private fun loadMore() {
        if (loading || endReached) return
        loading = true
        b.progress.visible(items.isEmpty())
        viewLifecycleOwner.lifecycleScope.launch {
            val next = loadPage(page)
            if (next.isEmpty()) endReached = true
            items += next; page++
            adapter.submitList(items.toList())
            b.progress.visible(false)
            b.empty.visible(items.isEmpty())
            loading = false
        }
    }

    override fun onDestroyView() { super.onDestroyView(); _b = null }
}

class MoviesFragment : PosterGridFragment() {
    override val titleRes = R.string.nav_movies
    override val categoryKind = "MOVIE"

    override suspend fun loadPage(page: Int) = ServiceLocator.content.movies(category, query, page).map {
        Row(it.uid, it.name, listOf(it.year, it.genre).filter { s -> s.isNotBlank() }.joinToString(" · "), it.posterUrl, payload = it)
    }

    override fun onOpen(r: Row) = showMovie(this, r.payload as MovieEntity)

    companion object {
        /** Movie details: poster info, description, resume/start, favourite. */
        fun showMovie(f: Fragment, m0: MovieEntity) {
            val ctx = f.requireContext()
            f.viewLifecycleOwner.lifecycleScope.launch {
                val m = ServiceLocator.content.movieDetails(m0)
                val h = ServiceLocator.content.historyFor(ItemType.MOVIE, m.uid)
                val fav = ServiceLocator.content.isFavorite(ItemType.MOVIE, m.uid)
                val meta = listOf(m.year, m.genre, if (m.durationSec > 0) Fmt.duration(m.durationSec * 1000) else "", m.rating)
                    .filter { it.isNotBlank() }.joinToString(" · ")
                val opts = mutableListOf<Pair<String, () -> Unit>>()
                if (h != null && h.positionMs > 0) opts += "${ctx.getString(R.string.resume)} (${Fmt.duration(h.positionMs)})" to { PlayerActivity.movie(ctx, m.uid) }
                opts += ctx.getString(if (h != null && h.positionMs > 0) R.string.from_start else R.string.play) to { PlayerActivity.movie(ctx, m.uid, fromStart = true) }
                opts += ctx.getString(if (fav) R.string.unfavorite else R.string.favorite) to {
                    f.viewLifecycleOwner.lifecycleScope.launch { ServiceLocator.content.toggleFavorite(ItemType.MOVIE, m.uid, m.name, m.posterUrl) }
                    Unit
                }
                AlertDialog.Builder(ctx).setTitle(m.name)
                    .setMessage(listOf(meta, m.description).filter { it.isNotBlank() }.joinToString("\n\n").ifEmpty { " " })
                    .setPositiveButton(opts[0].first) { _, _ -> opts[0].second() }
                    .setNeutralButton(opts.last().first) { _, _ -> opts.last().second() }
                    .apply { if (opts.size == 3) setNegativeButton(opts[1].first) { _, _ -> opts[1].second() } }
                    .show()
            }
        }
    }
}

class SeriesFragment : PosterGridFragment() {
    override val titleRes = R.string.nav_series
    override val categoryKind = "SERIES"

    override suspend fun loadPage(page: Int) = ServiceLocator.content.series(category, query, page).map {
        Row(it.uid, it.name, listOf(it.year, it.genre).filter { s -> s.isNotBlank() }.joinToString(" · "), it.posterUrl, payload = it)
    }

    override fun onOpen(r: Row) {
        (activity as? MainActivity)?.push(SeriesDetailFragment.newInstance((r.payload as SeriesEntity).uid))
    }
}
