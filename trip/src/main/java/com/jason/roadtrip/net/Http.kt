package com.jason.roadtrip.net

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Plain HTTP. Every service used here is free, keyless and shared, so requests identify the app. */
object Http {
    const val UA = "RoadTripPlanner/1.0 (Android; personal, non-commercial)"
    const val CLIENT_ID = "road-trip-planner-android"

    class Status(val code: Int, host: String, val body: String) : IOException("$host answered $code")

    fun get(url: String): String = String(bytes(url), Charsets.UTF_8)

    fun post(url: String, body: String, type: String): String =
        String(bytes(url, body.toByteArray(), type), Charsets.UTF_8)

    private val pool = java.util.concurrent.Executors.newCachedThreadPool { r -> Thread(r, "http").apply { isDaemon = true } }

    /**
     * One request that always ends within [totalMs]. Socket timeouts alone don't promise that: they
     * restart with every byte, and a server that stalled once held a request open for 16 minutes.
     */
    fun bytes(
        url: String, body: ByteArray? = null, type: String? = null,
        readMs: Int = 25_000, totalMs: Long = readMs + 15_000L,
    ): ByteArray {
        val live = java.util.concurrent.atomic.AtomicReference<HttpURLConnection?>()
        val job = pool.submit<ByteArray> { request(url, body, type, readMs, live) }
        try {
            return job.get(totalMs, java.util.concurrent.TimeUnit.MILLISECONDS)
        } catch (e: java.util.concurrent.TimeoutException) {
            job.cancel(true)
            pool.execute { runCatching { live.get()?.disconnect() } }
            throw IOException("${URL(url).host} is too slow")
        } catch (e: java.util.concurrent.ExecutionException) {
            throw e.cause ?: e
        }
    }

    private fun request(
        url: String, body: ByteArray?, type: String?, readMs: Int,
        live: java.util.concurrent.atomic.AtomicReference<HttpURLConnection?>,
    ): ByteArray {
        val u = URL(url)
        val c = u.openConnection() as HttpURLConnection
        live.set(c)
        c.connectTimeout = 12_000
        c.readTimeout = readMs
        c.setRequestProperty("User-Agent", UA)
        c.setRequestProperty("X-Client-Id", CLIENT_ID)
        try {
            if (body != null) {
                c.requestMethod = "POST"
                c.doOutput = true
                c.setRequestProperty("Content-Type", type)
                c.outputStream.use { it.write(body) }
            }
            val code = c.responseCode
            if (code !in 200..299) {
                val err = runCatching { c.errorStream?.use { String(it.readBytes()) } }.getOrNull() ?: ""
                throw Status(code, u.host, err.take(500))
            }
            val out = ByteArrayOutputStream()
            c.inputStream.use { it.copyTo(out) }
            return out.toByteArray()
        } catch (e: Status) {
            throw e
        } catch (e: IOException) {
            throw IOException("Can't reach ${u.host}", e)
        } finally {
            c.disconnect()
        }
    }

    /** Follows redirects by hand and returns the final address (for shared Google Maps short links). */
    fun resolve(url: String): String {
        var at = url
        repeat(6) {
            val c = URL(at).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 10_000
            c.readTimeout = 10_000
            c.setRequestProperty("User-Agent", UA)
            try {
                val next = if (c.responseCode in 300..399) c.getHeaderField("Location") else null
                at = URL(URL(at), next ?: return at).toString()
            } finally {
                c.disconnect()
            }
        }
        return at
    }
}
