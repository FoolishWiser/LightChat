package com.qingyu.aichat.update

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.qingyu.aichat.BuildConfig
import java.io.File
import java.net.HttpURLConnection
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * 应用内更新状态机：检查清单 → 下载（显示进度、可取消）→ 校验签名与版本 → 就绪等待安装。
 * 所有网络与文件工作在单独的后台线程完成，状态回调主线程。
 */
class UpdateManager(
    context: Context,
    manifestUrls: List<String>,
    userAgent: String
) {
    /** 兼容单源调用；应用入口使用主源优先、镜像回退的列表构造。 */
    constructor(context: Context, manifestUrl: String, userAgent: String) :
        this(context, listOf(manifestUrl), userAgent)

    private val manifestUrls = manifestUrls.map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    fun interface Listener {
        fun onUpdateState(state: UpdateState)
    }

    private val appContext = context.applicationContext
    private val client = UpdateClient(userAgent)
    private val installDir = File(appContext.filesDir, "updates")
    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "qingyu-update").apply { isDaemon = true }
    }
    private val listeners = CopyOnWriteArrayList<Listener>()
    private val lock = Any()

    @Volatile
    private var state: UpdateState = UpdateState.Idle
    private var cancelFlag: AtomicBoolean? = null
    private var connectionRef: AtomicReference<HttpURLConnection?>? = null

    @Volatile
    private var lastProgressAt = 0L

    fun state(): UpdateState = state

    fun addListener(listener: Listener) {
        if (!listeners.contains(listener)) listeners.add(listener)
    }

    fun removeListener(listener: Listener) {
        listeners.remove(listener)
    }

    fun hasConfiguredSource(): Boolean = manifestUrls.isNotEmpty()

    fun check() {
        synchronized(lock) {
            val current = state
            if (current is UpdateState.Checking || current is UpdateState.Downloading) return
        }
        if (manifestUrls.isEmpty()) {
            setState(UpdateState.Failed("未配置更新源"))
            return
        }
        setState(UpdateState.Checking)
        try {
            executor.execute {
                try {
                    val manifest = client.fetchLatestManifest(manifestUrls, BuildConfig.VERSION_CODE)
                    if (manifest.versionCode <= BuildConfig.VERSION_CODE) {
                        setState(UpdateState.UpToDate(manifest.versionName))
                    } else if (manifest.minSdk != null && Build.VERSION.SDK_INT < manifest.minSdk) {
                        // 不附带 manifest：避免界面把不兼容版本当成可重试下载。
                        setState(UpdateState.Failed("新版本需要 Android API ${manifest.minSdk}+，当前设备为 API ${Build.VERSION.SDK_INT}"))
                    } else {
                        setState(UpdateState.Available(manifest))
                    }
                } catch (e: Exception) {
                    setState(UpdateState.Failed("检查更新失败：" + (e.message?.takeIf { it.isNotBlank() } ?: "请稍后重试")))
                }
            }
        } catch (e: RejectedExecutionException) {
            setState(UpdateState.Failed("检查更新失败：后台线程不可用"))
        }
    }

    fun download() {
        val cancel: AtomicBoolean
        val ref: AtomicReference<HttpURLConnection?>
        val manifest: UpdateManifest
        synchronized(lock) {
            val current = state
            if (current is UpdateState.Downloading) return
            manifest = when (current) {
                is UpdateState.Available -> current.manifest
                is UpdateState.Failed -> current.manifest ?: return
                else -> return
            }
            if (manifest.versionCode <= BuildConfig.VERSION_CODE) return
            cancel = AtomicBoolean(false)
            ref = AtomicReference<HttpURLConnection?>(null)
            cancelFlag = cancel
            connectionRef = ref
        }
        lastProgressAt = 0L
        setState(UpdateState.Downloading(manifest, 0L, manifest.size))
        try {
            executor.execute {
                try {
                    val file = client.downloadApk(manifest, installDir, cancel, ref) { done, total ->
                        reportProgress(manifest, done, total, cancel)
                    }
                    if (cancel.get()) return@execute
                    val problem = ApkVerifier.verify(appContext, file, manifest)
                    if (cancel.get()) {
                        file.delete()
                        return@execute
                    }
                    if (problem != null) {
                        file.delete()
                        setState(UpdateState.Failed(problem, manifest))
                        return@execute
                    }
                    cleanupOldDownloads(file)
                    setState(UpdateState.Ready(manifest, file))
                } catch (e: UpdateCancelledException) {
                    if (!cancel.get()) setState(UpdateState.Failed("下载已取消", manifest))
                } catch (e: Exception) {
                    if (!cancel.get()) {
                        val message = e.message?.takeIf { it.isNotBlank() } ?: "请稍后重试"
                        setState(UpdateState.Failed("下载失败：$message", manifest))
                    }
                } finally {
                    synchronized(lock) {
                        if (cancelFlag === cancel) cancelFlag = null
                        if (connectionRef === ref) connectionRef = null
                    }
                }
            }
        } catch (e: RejectedExecutionException) {
            synchronized(lock) {
                if (cancelFlag === cancel) cancelFlag = null
                if (connectionRef === ref) connectionRef = null
            }
            setState(UpdateState.Failed("下载失败：后台线程不可用", manifest))
        }
    }

    fun cancelDownload() {
        val cancel: AtomicBoolean
        val ref: AtomicReference<HttpURLConnection?>
        synchronized(lock) {
            cancel = cancelFlag ?: return
            ref = connectionRef ?: return
            if (!cancel.compareAndSet(false, true)) return
        }
        try {
            ref.get()?.disconnect()
        } catch (_: Exception) {
        }
        val manifest = (state as? UpdateState.Downloading)?.manifest
        if (manifest != null) {
            setState(UpdateState.Failed("下载已取消", manifest))
        }
    }

    fun shutdown() {
        cancelDownload()
        executor.shutdownNow()
    }

    // ---------- 内部实现 ----------

    private fun reportProgress(manifest: UpdateManifest, done: Long, total: Long, cancel: AtomicBoolean) {
        val now = SystemClock.elapsedRealtime()
        if (done < total && now - lastProgressAt < 120L) return
        lastProgressAt = now
        val safeTotal = if (total > 0L) total else manifest.size
        val progress = UpdateState.Downloading(manifest, done.coerceIn(0L, safeTotal), safeTotal)
        synchronized(lock) {
            // 取消后仍在途的进度回调不能把状态写回 Downloading（否则界面会一直卡在下载中）。
            if (cancelFlag !== cancel || cancel.get()) return
            if (state !is UpdateState.Downloading) return
            setState(progress)
        }
    }

    private fun setState(newState: UpdateState) {
        state = newState
        if (Looper.myLooper() == Looper.getMainLooper()) {
            dispatch(newState)
        } else {
            mainHandler.post { dispatch(newState) }
        }
    }

    private fun dispatch(newState: UpdateState) {
        for (listener in listeners) {
            try {
                listener.onUpdateState(newState)
            } catch (_: Exception) {
            }
        }
    }

    private fun cleanupOldDownloads(keep: File) {
        val files = installDir.listFiles() ?: return
        for (file in files) {
            if (!file.isFile || file.name == keep.name) continue
            if (file.name.endsWith(".apk") || file.name.endsWith(".part")) {
                try {
                    file.delete()
                } catch (_: Exception) {
                }
            }
        }
    }
}
