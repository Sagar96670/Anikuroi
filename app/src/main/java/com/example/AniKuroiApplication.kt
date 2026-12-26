package com.example

import android.app.Application
import android.util.Log

class AniKuroiApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        // Install before Firebase, Facebook, Unity, Cast, or app services initialize.
        runCatching { CrashReporter.install(this) }
            .onFailure { Log.e("AniKuroiApp", "Crash reporting could not be installed", it) }
    }
}
