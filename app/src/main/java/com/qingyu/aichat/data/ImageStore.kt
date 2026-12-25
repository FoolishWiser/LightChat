package com.qingyu.aichat.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.media.ExifInterface
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.util.UUID
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 本地图片存储与压缩：
 * - 压缩后的聊天图片保存在 filesDir/images/<uuid>.jpg；
 * - 相机临时文件保存在 filesDir/camera；
 * - 导入时按 EXIF 方向摆正、最长边缩到 1280、透明区域铺白底、JPEG 80% 起步并压到 <= 500KB；
 * - 读取失败/损坏/超大图（OutOfMemoryError）安全返回 null。
 */
class ImageStore(context: Context) {

    private val appContext: Context = context.applicationContext

    val imagesDir: File = File(appContext.filesDir, DIR_IMAGES)
    val cameraDir: File = File(appContext.filesDir, DIR_CAMERA)

    /** 为拍照创建 filesDir/camera 下的临时文件并返回。 */
    fun createCameraFile(): File {
        ensureDir(cameraDir)
        val file = File(cameraDir, "camera_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}.jpg")
        try {
            file.createNewFile()
        } catch (_: Exception) {
            // 即使 createNewFile 失败也返回期望路径；调用方通过相机写入结果判断成败。
        }
        return file
    }

    /** 从 ContentResolver 读取并导入图片；失败返回 null。 */
    fun importUri(uri: Uri): StoredImage? {
        return importFrom {
            try {
                appContext.contentResolver.openInputStream(uri)
            } catch (_: Exception) {
                null
            }
        }
    }

    /** 从本地文件读取并导入图片；失败返回 null。 */
    fun importFile(file: File): StoredImage? {
        if (!file.isFile) return null
        return importFrom {
            try {
                FileInputStream(file)
            } catch (_: Exception) {
                null
            }
        }
    }

    /** 删除指定路径的图片文件（不存在或失败时静默忽略）。 */
    fun deleteFile(path: String) {
        if (path.isBlank()) return
        try {
            val file = File(path)
            if (file.isFile) file.delete()
        } catch (_: Exception) {
            // 删除失败不影响调用方主流程
        }
    }

    /** 清理 filesDir/camera 下超过 maxAgeMs 的临时拍照文件（默认 24 小时）。 */
    fun cleanupCameraTemp(maxAgeMs: Long = DEFAULT_CAMERA_MAX_AGE_MS) {
        try {
            val files = cameraDir.listFiles() ?: return
            val now = System.currentTimeMillis()
            for (file in files) {
                if (!file.isFile) continue
                if (now - file.lastModified() >= maxAgeMs) {
                    file.delete()
                }
            }
        } catch (_: Exception) {
            // 清理失败不影响主流程
        }
    }

    /** 清理 filesDir/images 下未被引用的孤儿图片（未引用且最后修改时间早于 minAgeMs 前，默认 1 小时）。 */
    fun cleanupOrphans(referencedPaths: Set<String>, minAgeMs: Long = DEFAULT_ORPHAN_MIN_AGE_MS) {
        try {
            val files = imagesDir.listFiles() ?: return
            val now = System.currentTimeMillis()
            for (file in files) {
                if (!file.isFile) continue
                if (file.absolutePath in referencedPaths) continue
                if (now - file.lastModified() >= minAgeMs) {
                    file.delete()
                }
            }
        } catch (_: Exception) {
            // 清理失败不影响主流程
        }
    }

    // ---------- 内部实现 ----------

    private fun importFrom(opener: () -> InputStream?): StoredImage? {
        var decoded: Bitmap? = null
        var oriented: Bitmap? = null
        var flattened: Bitmap? = null
        return try {
            // 1) 只读尺寸，校验是否为可识别的图片。
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            val boundsStream = opener() ?: return null
            boundsStream.use { stream -> BitmapFactory.decodeStream(stream, null, bounds) }
            val sourceWidth = bounds.outWidth
            val sourceHeight = bounds.outHeight
            if (sourceWidth <= 0 || sourceHeight <= 0) return null

            // 2) 读取 EXIF 方向；读取失败按正常方向处理。
            val orientation = readOrientation(opener)

            // 3) 计算采样率并解码。
            val options = BitmapFactory.Options().apply {
                inSampleSize = computeSampleSize(sourceWidth, sourceHeight)
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inScaled = false
            }
            decoded = opener()?.use { stream -> BitmapFactory.decodeStream(stream, null, options) }
            val rawBitmap = decoded ?: return null

            // 4) 按 EXIF 方向摆正（旋转/翻转）。
            val orientedBitmap = applyOrientation(rawBitmap, orientation)
            decoded = null
            if (orientedBitmap !== rawBitmap) rawBitmap.recycle()
            oriented = orientedBitmap

            // 5) 最长边缩到 1280（小图不放大），并把透明区域铺白底。
            val maxSide = max(orientedBitmap.width, orientedBitmap.height)
            val targetWidth: Int
            val targetHeight: Int
            if (maxSide > TARGET_MAX_SIDE) {
                val scale = TARGET_MAX_SIDE.toFloat() / maxSide
                targetWidth = max(1, (orientedBitmap.width * scale).roundToInt())
                targetHeight = max(1, (orientedBitmap.height * scale).roundToInt())
            } else {
                targetWidth = orientedBitmap.width
                targetHeight = orientedBitmap.height
            }
            flattened = flattenOnWhite(orientedBitmap, targetWidth, targetHeight)
            orientedBitmap.recycle()
            oriented = null

            // 6) JPEG 80% 起步压缩到 <= 500KB（必要时降画质再等比缩小）。
            val flatBitmap = flattened ?: return null
            val encoded = compressJpeg(flatBitmap) ?: return null
            flatBitmap.recycle()
            flattened = null

            // 7) 写入 filesDir/images/<uuid>.jpg。
            if (!ensureDir(imagesDir)) return null
            val outFile = File(imagesDir, "${UUID.randomUUID()}.jpg")
            try {
                outFile.outputStream().use { output -> output.write(encoded.bytes) }
            } catch (_: Exception) {
                outFile.delete()
                return null
            }
            StoredImage(
                path = outFile.absolutePath,
                mime = MIME_JPEG,
                width = encoded.width,
                height = encoded.height,
                size = encoded.bytes.size.toLong()
            )
        } catch (_: OutOfMemoryError) {
            null
        } catch (_: Exception) {
            null
        } finally {
            decoded?.let { if (!it.isRecycled) it.recycle() }
            oriented?.let { if (!it.isRecycled) it.recycle() }
            flattened?.let { if (!it.isRecycled) it.recycle() }
        }
    }

    private fun readOrientation(opener: () -> InputStream?): Int {
        return try {
            val stream = opener() ?: return ExifInterface.ORIENTATION_NORMAL
            stream.use { input ->
                ExifInterface(input).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            }
        } catch (_: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        } catch (_: OutOfMemoryError) {
            ExifInterface.ORIENTATION_NORMAL
        }
    }

    /** 选择 2 的幂采样率：既避免超大图解码 OOM，又让解码后最长边不小于 1280 以保住缩放质量。 */
    private fun computeSampleSize(width: Int, height: Int): Int {
        val maxSide = max(width, height)
        var sample = 1
        while (sample < MAX_SAMPLE_SIZE && maxSide / (sample * 2) >= TARGET_MAX_SIDE) {
            sample *= 2
        }
        return sample
    }

    private fun applyOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            else -> return bitmap
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    /** 新建 ARGB_8888 画布：先铺纯白底，再把源图按目标尺寸绘制上去（透明像素因此变为白色）。 */
    private fun flattenOnWhite(source: Bitmap, targetWidth: Int, targetHeight: Int): Bitmap {
        val result = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        canvas.drawColor(Color.WHITE)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        if (source.width == targetWidth && source.height == targetHeight) {
            canvas.drawBitmap(source, 0f, 0f, paint)
        } else {
            val matrix = Matrix()
            matrix.postScale(targetWidth.toFloat() / source.width, targetHeight.toFloat() / source.height)
            canvas.drawBitmap(source, matrix, paint)
        }
        return result
    }

    /** 从 JPEG 80% 起逐级降低画质；仍超过 500KB 则等比缩小后重试，直至满足大小或触到最小边长。 */
    private fun compressJpeg(source: Bitmap): Encoded? {
        var current: Bitmap = source
        var owned = false
        try {
            var shrinkRounds = 0
            while (true) {
                for (quality in INITIAL_QUALITY downTo MIN_QUALITY step 10) {
                    val bytes = encodeJpeg(current, quality) ?: return null
                    if (bytes.size <= MAX_FILE_BYTES) {
                        return Encoded(bytes, current.width, current.height)
                    }
                }
                if (shrinkRounds >= MAX_SHRINK_ROUNDS) break
                shrinkRounds++
                val newWidth = max(1, (current.width * SHRINK_FACTOR).roundToInt())
                val newHeight = max(1, (current.height * SHRINK_FACTOR).roundToInt())
                if (newWidth == current.width && newHeight == current.height) break
                if (max(newWidth, newHeight) < MIN_FALLBACK_SIDE) break
                val scaled = Bitmap.createScaledBitmap(current, newWidth, newHeight, true)
                if (scaled === current) break
                if (owned) current.recycle()
                current = scaled
                owned = true
            }
            val smallest = encodeJpeg(current, MIN_QUALITY) ?: return null
            return Encoded(smallest, current.width, current.height)
        } finally {
            if (owned && !current.isRecycled) current.recycle()
        }
    }

    private fun encodeJpeg(bitmap: Bitmap, quality: Int): ByteArray? {
        return try {
            val out = ByteArrayOutputStream()
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)) null else out.toByteArray()
        } catch (_: Exception) {
            null
        }
    }

    private fun ensureDir(dir: File): Boolean {
        if (dir.isDirectory) return true
        return try {
            dir.mkdirs() || dir.isDirectory
        } catch (_: Exception) {
            false
        }
    }

    private class Encoded(val bytes: ByteArray, val width: Int, val height: Int)

    private companion object {
        const val DIR_IMAGES = "images"
        const val DIR_CAMERA = "camera"
        const val MIME_JPEG = "image/jpeg"
        const val TARGET_MAX_SIDE = 1280
        const val MAX_FILE_BYTES = 500 * 1024
        const val INITIAL_QUALITY = 80
        const val MIN_QUALITY = 20
        const val MAX_SAMPLE_SIZE = 1024
        const val MAX_SHRINK_ROUNDS = 10
        const val SHRINK_FACTOR = 0.8
        const val MIN_FALLBACK_SIDE = 256
        const val DEFAULT_CAMERA_MAX_AGE_MS = 24L * 60L * 60L * 1000L
        const val DEFAULT_ORPHAN_MIN_AGE_MS = 60L * 60L * 1000L
    }
}
