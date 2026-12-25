package com.qingyu.aichat.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import com.qingyu.aichat.R
import com.qingyu.aichat.databinding.ActivityImageViewerBinding
import java.io.File

/** 全屏黑底图片查看页：读取本地图片文件，支持缩放与拖动。 */
class ImageViewerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityImageViewerBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityImageViewerBinding.inflate(layoutInflater)
        setContentView(binding.root)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, binding.root)
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE

        binding.viewerClose.setOnClickListener { finish() }
        val path = intent.getStringExtra(EXTRA_PATH)
        if (path.isNullOrBlank() || !isOwnedImage(path)) {
            showError()
            return
        }
        binding.viewerProgress.isVisible = true
        binding.viewerError.isVisible = false
        Thread({
            val bitmap = ImageLoader.decodeSampled(path, decodeTarget(), decodeTarget())
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (bitmap != null) {
                    binding.viewerProgress.isVisible = false
                    binding.viewerImage.setImageBitmap(bitmap)
                } else {
                    showError()
                }
            }
        }, "qingyu-image-viewer").start()
    }

    /** 只允许查看应用私有目录下的图片，拒绝任意文件路径。 */
    private fun isOwnedImage(path: String): Boolean {
        return try {
            val file = File(path).canonicalFile
            val root = filesDir.canonicalFile
            file.isFile && file.path.startsWith(root.path + File.separator)
        } catch (_: Exception) {
            false
        }
    }

    private fun decodeTarget(): Int {
        val dm = resources.displayMetrics
        return maxOf(dm.widthPixels, dm.heightPixels, 1080).coerceAtMost(2560)
    }

    private fun showError() {
        binding.viewerProgress.isVisible = false
        binding.viewerError.isVisible = true
        binding.viewerImage.setImageDrawable(null)
    }

    companion object {
        private const val EXTRA_PATH = "extra_path"

        fun intent(context: Context, path: String): Intent {
            return Intent(context, ImageViewerActivity::class.java).putExtra(EXTRA_PATH, path)
        }
    }
}
