package com.home.candy

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/** Small picture loader (https or another app's content://): two threads and an in-memory cache. */
object Images {
    private val pool = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())
    private const val MAX_WIDTH = 960
    private val cache = object : LruCache<String, Bitmap>(12 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    /** [onFail] runs on the main thread if the picture can't be loaded (gone, expired link…). */
    fun load(url: String, into: ImageView, onFail: (() -> Unit)? = null) {
        into.tag = url
        cache.get(url)?.let { into.setImageBitmap(it); return }
        val resolver = into.context.applicationContext.contentResolver
        pool.execute {
            val bmp = runCatching {
                val bytes = if (url.startsWith("content://") || url.startsWith("android.resource://")) {
                    resolver.openInputStream(android.net.Uri.parse(url))!!.use { it.readBytes() }
                } else {
                    val c = URL(url).openConnection() as HttpURLConnection
                    c.connectTimeout = 8000; c.readTimeout = 8000
                    c.inputStream.use { it.readBytes() }
                }
                // Apps share pictures up to 4K: decode at about the card's size, not the file's.
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                var sample = 1
                while (bounds.outWidth / (sample * 2) >= MAX_WIDTH) sample *= 2
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            }.getOrNull() ?: run { onFail?.let { f -> main.post { if (into.tag == url) f() } }; return@execute }
            cache.put(url, bmp)
            main.post { if (into.tag == url) into.setImageBitmap(bmp) }
        }
    }
}
