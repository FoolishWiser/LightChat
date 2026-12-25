package com.qingyu.aichat.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import com.qingyu.aichat.R
import java.io.File
import java.util.concurrent.Executors

/** 本地图片异步加载：LruCache 上限 16MB 且不超过可用堆的 1/8，按目标尺寸降采样，tag 防错位。 */
object ImageLoader {

    private val cache: LruCache<String, Bitmap> = run {
        val maxKb = (Runtime.getRuntime().maxMemory() / 1024L / 8L).coerceAtMost(16L * 1024L).coerceAtLeast(1024L).toInt()
        object : LruCache<String, Bitmap>(maxKb) {
            override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
        }
    }

    private val executor = Executors.newFixedThreadPool(2) { r ->
        Thread(r, "qingyu-image-loader").apply { isDaemon = true }
    }
    private val main = Handler(Looper.getMainLooper())

    fun load(view: ImageView, path: String, reqW: Int, reqH: Int, onFailed: (() -> Unit)? = null) {
        val w = if (reqW > 0) reqW else 512
        val h = if (reqH > 0) reqH else 512
        val key = "$path@${w}x$h"
        view.setTag(R.id.tag_image_loader, key)
        val cached = cache.get(key)
        if (cached != null && !cached.isRecycled) {
            view.setImageBitmap(cached)
            return
        }
        executor.execute {
            val bitmap = decodeSampled(path, w, h)
            main.post {
                if (view.getTag(R.id.tag_image_loader) != key) return@post
                if (bitmap != null) {
                    cache.put(key, bitmap)
                    view.setImageBitmap(bitmap)
                } else {
                    onFailed?.invoke()
                }
            }
        }
    }

    fun cancel(view: ImageView) {
        view.setTag(R.id.tag_image_loader, null)
    }

    fun clearCache() {
        cache.evictAll()
    }

    /** 按目标宽高降采样解码本地文件；文件不存在、损坏或内存不足时返回 null。 */
    fun decodeSampled(path: String, reqW: Int, reqH: Int): Bitmap? {
        val file = File(path)
        if (!file.isFile) return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            val halfW = (bounds.outWidth / 2).coerceAtLeast(1)
            val halfH = (bounds.outHeight / 2).coerceAtLeast(1)
            val targetW = reqW.coerceAtLeast(1)
            val targetH = reqH.coerceAtLeast(1)
            while (halfW / sample >= targetW && halfH / sample >= targetH) sample *= 2
            val options = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            BitmapFactory.decodeFile(path, options)
        } catch (_: OutOfMemoryError) {
            null
        } catch (_: Throwable) {
            null
        }
    }
}
