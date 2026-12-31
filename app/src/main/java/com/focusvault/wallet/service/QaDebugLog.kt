package com.focusvault.wallet.service

import com.focusvault.wallet.BuildConfig
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

/**
 * QA-only ring buffer for Accessibility Service diagnostics.
 *
 * Completely inert in normal builds: [log] is a no-op when BuildConfig.QA_MODE
 * is false, so no strings are formatted or retained outside QA builds.
 */
object QaDebugLog {
    private const val MAX_LINES = 60

    private val lock = Any()
    private val lines = ArrayDeque<String>(MAX_LINES)

    fun log(msg: String) {
        if (!BuildConfig.QA_MODE) return
        val stamp = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())
        synchronized(lock) {
            if (lines.size >= MAX_LINES) lines.removeFirst()
            lines.addLast("$stamp $msg")
        }
    }

    fun dump(): String = synchronized(lock) {
        if (!BuildConfig.QA_MODE) "" else lines.joinToString("\n")
    }

    fun clear() {
        if (!BuildConfig.QA_MODE) return
        synchronized(lock) { lines.clear() }
    }
}
