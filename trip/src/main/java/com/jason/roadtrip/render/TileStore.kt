package com.jason.roadtrip.render

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import com.jason.roadtrip.net.Http
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * OpenStreetMap's standard tiles. Follows their usage policy: only tiles actually on screen are
 * asked for (no preloading), each is kept for 7 days, and requests name the app.
 */
class TileStore(context: Context, private val onTile: () -> Unit) {
    private val dir = File(context.cacheDir, "tiles").apply { mkdirs() }
    private val mem = LruCache<String, Bitmap>(120)
    private val pending = ConcurrentHashMap.newKeySet<String>()
    private val failed = ConcurrentHashMap<String, Long>()
    private val main = Handler(Looper.getMainLooper())
    // Newest request first, so the view you're looking at fills in before the one you panned past.
    private val queue = object : LinkedBlockingDeque<Runnable>() {
        override fun offer(e: Runnable) = super.offerFirst(e)
    }
    private val pool = ThreadPoolExecutor(2, 2, 10, TimeUnit.SECONDS, queue).apply { allowCoreThreadTimeOut(true) }

    fun get(z: Int, x: Int, y: Int): Bitmap? {
        val key = "$z-$x-$y"
        mem.get(key)?.let { return it }
        val bad = failed[key]
        if (bad != null && System.currentTimeMillis() - bad < 30_000) return null
        if (pending.add(key)) pool.execute { load(key, z, x, y) }
        return null
    }

    /** Only what's already in memory: used to stand in for a tile that is still loading. */
    fun peek(z: Int, x: Int, y: Int): Bitmap? = mem.get("$z-$x-$y")

    private fun load(key: String, z: Int, x: Int, y: Int) {
        try {
            val f = File(dir, key)
            val fresh = f.exists() && System.currentTimeMillis() - f.lastModified() < 7 * 86_400_000L
            var bytes = if (fresh) f.readBytes() else null
            if (bytes == null) {
                bytes = try {
                    Http.bytes("https://tile.openstreetmap.org/$z/$x/$y.png", readMs = 15_000).also { b ->
                        val tmp = File(dir, "$key.tmp")
                        tmp.writeBytes(b)
                        tmp.renameTo(f)
                    }
                } catch (e: Exception) {
                    // No signal: an old tile beats a blank one.
                    if (f.exists()) f.readBytes() else throw e
                }
            }
            val b = bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) } ?: throw IllegalStateException("bad tile")
            mem.put(key, b)
            failed.remove(key)
            main.post(onTile)
        } catch (e: Exception) {
            failed[key] = System.currentTimeMillis()
        } finally {
            pending.remove(key)
        }
    }

    fun close() = pool.shutdown()

    /** Test hook. */
    internal fun put(z: Int, x: Int, y: Int, b: Bitmap) { mem.put("$z-$x-$y", b) }

    fun trim() {
        pool.execute {
            val old = System.currentTimeMillis() - 30 * 86_400_000L
            dir.listFiles()?.forEach { if (it.lastModified() < old) it.delete() }
        }
    }
}
