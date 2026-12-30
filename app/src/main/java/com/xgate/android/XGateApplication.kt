package com.xgate.android

import android.app.Application
import com.xgate.android.core.PrefsStore

class XGateApplication : Application() {
    lateinit var prefs: PrefsStore
        private set

    override fun onCreate() {
        super.onCreate()
        prefs = PrefsStore(this)
    }
}
