package com.usbboost.app

import android.content.Context
import java.util.concurrent.ConcurrentHashMap

object SessionRegistry {
    private const val PREFS = "usb_boost_sessions"
    private const val KEY_IDS = "ids"
    private const val MAX_SESSIONS = 32

    private val live = ConcurrentHashMap<Int, Long>()
    private val owners = ConcurrentHashMap<Int, String>()

    @Synchronized
    fun restore(context: Context) {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_IDS, "")
            .orEmpty()
        raw.split(',')
            .mapNotNull { parseEntry(it) }
            .forEach { (id, owner) ->
                if (live.putIfAbsent(id, 0L) == null && owner != null) owners[id] = owner
            }
    }

    fun remember(context: Context, id: Int, packageName: String?) {
        if (id <= 0) return
        live[id] = System.currentTimeMillis()
        if (packageName.isNullOrBlank()) owners.remove(id) else owners[id] = packageName
        trim()
        persist(context)
    }

    fun forget(context: Context, id: Int) {
        owners.remove(id)
        if (live.remove(id) != null) persist(context)
    }

    fun snapshot(): Set<Int> = live.keys.toSet()

    /** Session id to the app that announced it, where the app said who it was. */
    fun packages(): Map<Int, String> = owners.toMap()

    /** "847:com.spotify.music", or a bare "847" as written before 2.7.0. */
    internal fun parseEntry(entry: String): Pair<Int, String?>? {
        val id = entry.substringBefore(':').toIntOrNull()?.takeIf { it > 0 } ?: return null
        return id to entry.substringAfter(':', "").ifBlank { null }
    }

    internal fun formatEntry(id: Int, owner: String?): String =
        if (owner == null) "$id" else "$id:$owner"

    fun hasRealSession(): Boolean = live.keys.any { it > 0 }

    private fun trim() {
        if (live.size <= MAX_SESSIONS) return
        val extra = live.entries.sortedBy { it.value }.take(live.size - MAX_SESSIONS)
        extra.forEach {
            if (live.remove(it.key, it.value)) owners.remove(it.key)
        }
    }

    private fun persist(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_IDS, live.keys.joinToString(",") { formatEntry(it, owners[it]) })
            .apply()
    }
}
