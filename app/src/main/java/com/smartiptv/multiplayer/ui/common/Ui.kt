package com.smartiptv.multiplayer.ui.common

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.Toast
import coil.ImageLoader
import coil.disk.DiskCache
import coil.load
import coil.memory.MemoryCache
import coil.size.Scale
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Image loading tuned for low-RAM TV boxes: small decoded sizes, bounded caches. */
object Images {
    @Volatile private var loader: ImageLoader? = null

    fun loader(ctx: Context): ImageLoader = loader ?: synchronized(this) {
        loader ?: ImageLoader.Builder(ctx.applicationContext)
            .memoryCache { MemoryCache.Builder(ctx).maxSizePercent(0.12).build() }
            .diskCache { DiskCache.Builder().directory(ctx.cacheDir.resolve("images")).maxSizeBytes(80L * 1024 * 1024).build() }
            .okHttpClient { com.smartiptv.multiplayer.core.Http.client() }
            .crossfade(false)
            .allowRgb565(true)
            .respectCacheHeaders(false)
            .build().also { loader = it }
    }

    fun load(v: ImageView, url: String, fallbackText: String) {
        val placeholder = monogram(v.context, fallbackText)
        if (url.isBlank() || !(url.startsWith("http://") || url.startsWith("https://"))) { v.setImageDrawable(placeholder); return }
        v.load(url, loader(v.context)) {
            placeholder(placeholder); error(placeholder); fallback(placeholder)
            size(320, 320); scale(Scale.FIT)
        }
    }

    private val cache = HashMap<String, Drawable>()

    /** Coloured initials tile when no logo is available. */
    fun monogram(ctx: Context, text: String): Drawable = synchronized(cache) {
        val label = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.let { w ->
            if (text.length <= 4) text.uppercase() else w.take(2).joinToString("") { it.take(1) }.uppercase()
        }.ifEmpty { "TV" }
        cache.getOrPut(label) {
            val size = 96
            val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.RGB_565)
            val c = Canvas(bmp)
            val hue = (label.hashCode() and 0x7fffffff) % 360
            c.drawColor(Color.HSVToColor(floatArrayOf(hue.toFloat(), 0.45f, 0.42f)))
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textAlign = Paint.Align.CENTER; isFakeBoldText = true
                textSize = if (label.length <= 2) 44f else 30f }
            c.drawText(label, size / 2f, size / 2f - (p.descent() + p.ascent()) / 2, p)
            BitmapDrawable(ctx.resources, bmp)
        }
    }
}

object Fmt {
    private val hm = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val day = SimpleDateFormat("EEE d MMM", Locale.getDefault())
    private val full = SimpleDateFormat("d MMM yyyy HH:mm", Locale.getDefault())
    fun time(ms: Long): String = hm.format(Date(ms))
    fun day(ms: Long): String = day.format(Date(ms))
    fun dateTime(ms: Long): String = full.format(Date(ms))
    fun range(a: Long, b: Long) = "${time(a)}–${time(b)}"
    fun duration(ms: Long): String {
        val m = ms / 60000
        return if (m >= 60) "${m / 60}h ${m % 60}m" else "${m}m"
    }
}

fun Context.toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

fun View.visible(v: Boolean) { visibility = if (v) View.VISIBLE else View.GONE }

/** Debounced text listener (search boxes). */
fun EditText.onTextChangedDebounced(delayMs: Long = 350, block: (String) -> Unit) {
    var pending: Runnable? = null
    addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun afterTextChanged(s: Editable?) {
            pending?.let { removeCallbacks(it) }
            pending = Runnable { block(s?.toString().orEmpty()) }.also { postDelayed(it, delayMs) }
        }
    })
}
