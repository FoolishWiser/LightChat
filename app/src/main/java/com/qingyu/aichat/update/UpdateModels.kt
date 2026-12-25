package com.qingyu.aichat.update

import java.io.File

/** 更新清单：由公开更新源上的 update.json 解析而来，APK 地址只允许指向同一来源目录。 */
data class UpdateManifest(
    val versionCode: Int,
    val versionName: String,
    val apkUrl: String,
    val apkFileName: String,
    val sha256: String,
    val size: Long,
    val minSdk: Int?,
    val notes: String
)

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data class UpToDate(val latestVersion: String) : UpdateState
    data class Available(val manifest: UpdateManifest) : UpdateState
    data class Downloading(val manifest: UpdateManifest, val downloaded: Long, val total: Long) : UpdateState
    data class Ready(val manifest: UpdateManifest, val file: File) : UpdateState
    data class Failed(val message: String, val manifest: UpdateManifest? = null) : UpdateState
}

class UpdateException(message: String) : Exception(message)

class UpdateCancelledException : Exception("下载已取消")
