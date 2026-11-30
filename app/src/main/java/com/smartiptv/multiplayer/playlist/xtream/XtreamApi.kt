package com.smartiptv.multiplayer.playlist.xtream

import retrofit2.converter.kotlinx.serialization.asConverterFactory
import com.smartiptv.multiplayer.core.Http
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import okhttp3.MediaType.Companion.toMediaType
import retrofit2.Retrofit
import retrofit2.http.GET
import retrofit2.http.QueryMap

/**
 * Xtream Codes compatible "player_api.php". Only for accounts the user is
 * authorised to use - credentials are entered by the user.
 * Responses are read as JsonElement because providers mix numbers/strings.
 */
interface XtreamApi {
    @GET("player_api.php")
    suspend fun call(@QueryMap(encoded = false) params: Map<String, String>): JsonElement

    companion object {
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }

        fun create(server: String): XtreamApi {
            val base = normalizeServer(server) + "/"
            return Retrofit.Builder()
                .baseUrl(base)
                .client(Http.client())
                .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
                .build()
                .create(XtreamApi::class.java)
        }

        /** "host:8080" -> "http://host:8080", strips trailing slash and /player_api.php. */
        fun normalizeServer(s: String): String {
            var v = s.trim().removeSuffix("/").removeSuffix("/player_api.php").removeSuffix("/get.php")
            if (!v.contains("://")) v = "http://$v"
            return v.removeSuffix("/")
        }
    }
}

/**
 * Stream URLs are stored WITHOUT credentials: `xtream://<playlistId>/<kind>/<id>.<ext>`.
 * They are resolved to the real URL only at playback time from SecureStore.
 */
object XtreamUrls {
    fun placeholder(playlistId: Long, kind: String, id: String, ext: String) = "xtream://$playlistId/$kind/$id.$ext"

    fun isPlaceholder(url: String) = url.startsWith("xtream://")

    data class Parts(val playlistId: Long, val kind: String, val file: String)

    fun parse(url: String): Parts? {
        if (!isPlaceholder(url)) return null
        val rest = url.removePrefix("xtream://").split('/')
        if (rest.size < 3) return null
        return Parts(rest[0].toLongOrNull() ?: return null, rest[1], rest[2])
    }

    fun resolve(url: String, server: String, user: String, pass: String): String {
        val p = parse(url) ?: return url
        val enc = { s: String -> java.net.URLEncoder.encode(s, "UTF-8") }
        return "${XtreamApi.normalizeServer(server)}/${p.kind}/${enc(user)}/${enc(pass)}/${p.file}"
    }

    /** Xtream timeshift: /timeshift/<user>/<pass>/<minutes>/<YYYY-MM-DD:HH-mm>/<streamId>.ts */
    fun timeshift(server: String, user: String, pass: String, streamId: String, startUtcMs: Long, minutes: Int): String {
        val f = java.text.SimpleDateFormat("yyyy-MM-dd:HH-mm", java.util.Locale.US)
        f.timeZone = java.util.TimeZone.getTimeZone("UTC")
        val enc = { s: String -> java.net.URLEncoder.encode(s, "UTF-8") }
        return "${XtreamApi.normalizeServer(server)}/timeshift/${enc(user)}/${enc(pass)}/$minutes/${f.format(java.util.Date(startUtcMs))}/$streamId.ts"
    }
}
