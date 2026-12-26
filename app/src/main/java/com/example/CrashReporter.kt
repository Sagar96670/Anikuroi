package com.example

import android.content.Context
import android.util.Log
import java.io.PrintWriter
import java.io.StringWriter
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Small, dependency-free crash capture installed before optional SDKs/services.
 * Persistence is best-effort and must never become a second crash source.
 */
object CrashReporter {
    private const val TAG = "AniKuroiCrash"
    private const val PREFS = "anikuroi_crash_report"
    private const val KEY_PENDING = "pending_report"
    private val handlingCrash = AtomicBoolean(false)

    fun install(context: Context) {
        val appContext = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        if (previous is CrashHandler) return
        Thread.setDefaultUncaughtExceptionHandler(CrashHandler(appContext, previous))
    }

    fun pendingReport(context: Context): String? = runCatching {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_PENDING, null)
            ?.takeIf { it.isNotBlank() }
    }.onFailure { Log.w(TAG, "Could not read pending crash report", it) }.getOrNull()

    fun clearPendingReport(context: Context) {
        runCatching {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().remove(KEY_PENDING).commit()
        }.onFailure { Log.w(TAG, "Could not clear pending crash report", it) }
    }

    private class CrashHandler(
        private val context: Context,
        private val previous: Thread.UncaughtExceptionHandler?
    ) : Thread.UncaughtExceptionHandler {
        override fun uncaughtException(thread: Thread, error: Throwable) {
            if (CrashReporter.handlingCrash.compareAndSet(false, true)) {
                runCatching {
                    val writer = StringWriter()
                    error.printStackTrace(PrintWriter(writer))
                    val report = buildString {
                        appendLine("AniKuroi crash report")
                        appendLine("Thread: ${thread.name}")
                        appendLine("Time: ${System.currentTimeMillis()}")
                        append(writer.toString())
                    }.takeLast(48_000)
                    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                        .edit().putString(KEY_PENDING, report).commit()
                }.onFailure { Log.e(TAG, "Crash report could not be persisted", it) }
            }
            // Preserve Android's normal fatal-crash handling and process termination.
            previous?.uncaughtException(thread, error)
                ?: runCatching { android.os.Process.killProcess(android.os.Process.myPid()) }
        }
    }
}
