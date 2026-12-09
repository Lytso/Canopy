package net.typeblog.shelter.util

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class AuditEvent(
    val timestamp: Long,
    val category: String,
    val profile: String,
    val pkg: String,
    val detail: String
) {
    fun formattedTime(): String {
        val sdf = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)
        return sdf.format(Date(timestamp))
    }
}

object AuditLogManager {
    private const val MAX_ENTRIES = 300
    private val lock = Any()

    fun log(category: String, profile: String, pkg: String = "-", detail: String) {
        synchronized(lock) {
            try {
                val storage = LocalStorageManager.getInstance()
                val raw = storage.getString(LocalStorageManager.PREF_AUDIT_LOG_JSON)
                val arr = if (raw.isNullOrBlank()) JSONArray() else JSONArray(raw)
                val obj = JSONObject().apply {
                    put("ts", System.currentTimeMillis())
                    put("cat", category)
                    put("prof", profile)
                    put("pkg", pkg)
                    put("msg", detail)
                }
                val next = JSONArray()
                next.put(obj)
                val limit = minOf(arr.length(), MAX_ENTRIES - 1)
                for (i in 0 until limit) {
                    next.put(arr.getJSONObject(i))
                }
                storage.setString(LocalStorageManager.PREF_AUDIT_LOG_JSON, next.toString())
            } catch (_: Exception) {
                // Never crash caller on logging failure
            }
        }
    }

    fun getEvents(categoryFilter: String? = null): List<AuditEvent> {
        synchronized(lock) {
            return try {
                val raw = LocalStorageManager.getInstance()
                    .getString(LocalStorageManager.PREF_AUDIT_LOG_JSON)
                if (raw.isNullOrBlank()) return emptyList()
                val arr = JSONArray(raw)
                val out = ArrayList<AuditEvent>(arr.length())
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val cat = o.optString("cat", "SYS")
                    if (categoryFilter != null && !cat.equals(categoryFilter, ignoreCase = true)) {
                        continue
                    }
                    out.add(
                        AuditEvent(
                            timestamp = o.optLong("ts", 0L),
                            category = cat,
                            profile = o.optString("prof", "MAIN"),
                            pkg = o.optString("pkg", "-"),
                            detail = o.optString("msg", "")
                        )
                    )
                }
                out
            } catch (_: Exception) {
                emptyList()
            }
        }
    }

    fun clear() {
        synchronized(lock) {
            LocalStorageManager.getInstance().remove(LocalStorageManager.PREF_AUDIT_LOG_JSON)
        }
    }
}
