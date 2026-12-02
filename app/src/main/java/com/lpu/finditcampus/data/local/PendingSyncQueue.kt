package com.lpu.finditcampus.data.local

import android.content.Context

interface PendingSyncStorage {
    fun readEntries(): List<String>
    fun writeEntries(entries: List<String>)
}

class SharedPrefsPendingSyncStorage(
    context: Context,
    prefsName: String,
    private val key: String
) : PendingSyncStorage {
    private val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)

    override fun readEntries(): List<String> {
        val raw = prefs.getString(key, null).orEmpty()
        if (raw.isBlank()) return emptyList()
        return raw.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
    }

    override fun writeEntries(entries: List<String>) {
        if (entries.isEmpty()) {
            prefs.edit().remove(key).apply()
        } else {
            prefs.edit().putString(key, entries.joinToString("\n")).apply()
        }
    }
}

class InMemoryPendingSyncStorage : PendingSyncStorage {
    private var stored: List<String> = emptyList()
    override fun readEntries(): List<String> = stored
    override fun writeEntries(entries: List<String>) {
        stored = entries.toList()
    }
}

/**
 * Thread-safe bounded FIFO queue backed by [PendingSyncStorage] (SharedPreferences on Android,
 * in-memory by default in unit tests) so transient offline failures survive process restarts.
 */
class PendingSyncQueue(
    private val storage: PendingSyncStorage,
    private val maxEntries: Int = 50
) {
    private val lock = Any()
    private val entries = LinkedHashSet<String>().apply {
        addAll(storage.readEntries())
    }

    fun enqueue(entry: String) {
        val clean = entry.trim()
        if (clean.isEmpty()) return
        synchronized(lock) {
            if (clean !in entries && entries.size >= maxEntries) {
                val oldest = entries.firstOrNull()
                if (oldest != null) entries.remove(oldest)
            }
            entries.add(clean)
            storage.writeEntries(entries.toList())
        }
    }

    fun remove(entry: String) {
        synchronized(lock) {
            if (entries.remove(entry.trim())) {
                storage.writeEntries(entries.toList())
            }
        }
    }

    fun snapshot(): List<String> = synchronized(lock) { entries.toList() }

    fun size(): Int = synchronized(lock) { entries.size }

    fun clear() {
        synchronized(lock) {
            if (entries.isNotEmpty()) {
                entries.clear()
                storage.writeEntries(emptyList())
            }
        }
    }

    companion object {
        fun forContext(
            context: Context?,
            prefsName: String,
            key: String,
            overrideStorage: PendingSyncStorage? = null
        ): PendingSyncQueue {
            val backing = overrideStorage
                ?: context?.let { SharedPrefsPendingSyncStorage(it, prefsName, key) }
                ?: InMemoryPendingSyncStorage()
            return PendingSyncQueue(backing)
        }
    }
}
