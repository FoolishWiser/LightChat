package com.qingyu.aichat

import android.app.Application
import androidx.appcompat.app.AppCompatDelegate

class QingyuApp : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
        graph = AppGraph(this)
    }
}
