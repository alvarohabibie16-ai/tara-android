package com.utaraintellegence.tara.assistant

import android.os.SystemClock
import android.util.Log
import java.util.ArrayDeque

object AssistantDiagnostics {
    data class Entry(
        val name: String,
        val durationMillis: Long?,
        val elapsedMillis: Long,
    ) {
        fun displayText(): String = if (durationMillis == null) {
            "$name · —"
        } else {
            "$name · ${durationMillis}ms"
        }
    }

    private const val TAG = "TaraDiagnostics"
    private const val MAX_ENTRIES = 12
    private val lock = Any()
    private val entries = ArrayDeque<Entry>()

    fun record(name: String, startedAtMillis: Long? = null): Entry {
        val now = SystemClock.elapsedRealtime()
        val entry = Entry(name, startedAtMillis?.let { (now - it).coerceAtLeast(0L) }, now)
        synchronized(lock) {
            entries.addFirst(entry)
            while (entries.size > MAX_ENTRIES) entries.removeLast()
        }
        val duration = entry.durationMillis?.let { " duration_ms=$it" }.orEmpty()
        Log.i(TAG, "$name$duration")
        return entry
    }

    fun snapshot(): List<Entry> = synchronized(lock) { entries.toList() }
}
