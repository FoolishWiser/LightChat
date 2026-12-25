package com.qingyu.aichat

import android.content.Context
import android.os.Build
import com.qingyu.aichat.core.ChatController
import com.qingyu.aichat.data.AppDatabase
import com.qingyu.aichat.data.ChatRepository
import com.qingyu.aichat.data.ImageStore
import com.qingyu.aichat.net.OpenCodeClient
import com.qingyu.aichat.net.SearchClient
import com.qingyu.aichat.settings.SecretStore
import com.qingyu.aichat.settings.SettingsStore
import com.qingyu.aichat.tools.WebFetchClient
import com.qingyu.aichat.update.UpdateManager

/** 应用级依赖图。由 QingyuApp 在 onCreate 中创建一次。 */
class AppGraph(context: Context) {
    private val appContext = context.applicationContext

    val settings = SettingsStore(appContext)
    val secrets = SecretStore(appContext)
    val imageStore = ImageStore(appContext)
    private val database = AppDatabase(appContext)
    val repository = ChatRepository(database, imageStore)

    private val userAgent = "QingyuChat/" + BuildConfig.VERSION_NAME + " (Android; " + Build.MODEL + ")"
    val api = OpenCodeClient(userAgent)
    val searchClient = SearchClient(userAgent)
    val webFetch = WebFetchClient(
        "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
    )

    /** 公开更新：Gitee 主源优先，GitHub 镜像在首个源不可用或未提供更新时回退。 */
    val updates = UpdateManager(
        appContext,
        listOf(BuildConfig.UPDATE_MANIFEST_URL, BuildConfig.UPDATE_MIRROR_MANIFEST_URL),
        userAgent
    )

    val chat = ChatController(
        appContext,
        settings,
        secrets,
        imageStore,
        repository,
        api,
        searchClient,
        webFetch
    )
}
