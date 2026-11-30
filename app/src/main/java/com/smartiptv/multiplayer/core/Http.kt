package com.smartiptv.multiplayer.core

import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit

/** One shared OkHttp client (connection pool) for playlists, EPG, probes and the player. */
object Http {
    const val DEFAULT_UA = "SmartIPTV-Multiplayer/2.0 (Linux; Android)"

    @Volatile private var client: OkHttpClient? = null
    @Volatile var timeoutSeconds: Long = 20

    fun client(): OkHttpClient = client ?: synchronized(this) {
        client ?: build(timeoutSeconds).also { client = it }
    }

    /** Rebuilds the client after the network timeout setting changes. */
    fun reconfigure(timeoutSec: Long) {
        timeoutSeconds = timeoutSec.coerceIn(5, 120)
        synchronized(this) { client = build(timeoutSeconds) }
    }

    private fun build(t: Long) = OkHttpClient.Builder()
        .connectTimeout(t, TimeUnit.SECONDS)
        .readTimeout(t, TimeUnit.SECONDS)
        .callTimeout(0, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(true)
        .addInterceptor(RetryInterceptor(maxRetries = 2))
        .addInterceptor { chain ->
            val req = chain.request()
            val r = if (req.header("User-Agent") == null) req.newBuilder().header("User-Agent", DEFAULT_UA).build() else req
            chain.proceed(r)
        }
        .build()
    // TLS: OkHttp uses the platform trust store, which includes the ISRG roots
    // added via network_security_config. Certificate validation is never disabled.
}

/** Bounded retry with backoff for idempotent requests (GET/HEAD) on IO errors and 5xx. */
class RetryInterceptor(private val maxRetries: Int) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val req = chain.request()
        val idempotent = req.method == "GET" || req.method == "HEAD"
        var attempt = 0
        var last: IOException? = null
        while (true) {
            try {
                val resp = chain.proceed(req)
                if (!idempotent || resp.code < 500 || attempt >= maxRetries) return resp
                resp.close()
            } catch (e: IOException) {
                last = e
                if (!idempotent || attempt >= maxRetries || chain.call().isCanceled()) throw e
            }
            attempt++
            DiagLog.w("http", "retry $attempt ${req.url.host}${req.url.encodedPath} (${last?.javaClass?.simpleName ?: "5xx"})")
            try { Thread.sleep(500L * (1 shl attempt)) } catch (_: InterruptedException) { throw last ?: IOException("interrupted") }
        }
    }
}
