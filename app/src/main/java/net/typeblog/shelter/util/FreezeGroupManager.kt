package net.typeblog.shelter.util

import org.json.JSONArray
import org.json.JSONObject

data class FreezeGroup(
    val id: String,
    val name: String,
    val packages: List<String>
)

object FreezeGroupManager {
    fun getGroups(): MutableList<FreezeGroup> {
        val raw = LocalStorageManager.getInstance()
            .getString(LocalStorageManager.PREF_FREEZE_GROUPS_JSON)
        if (raw.isNullOrBlank()) return mutableListOf()
        return try {
            val arr = JSONArray(raw)
            val list = mutableListOf<FreezeGroup>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val pkgsArr = o.optJSONArray("packages") ?: JSONArray()
                val pkgs = mutableListOf<String>()
                for (j in 0 until pkgsArr.length()) {
                    val p = pkgsArr.optString(j)
                    if (p.isNotBlank()) pkgs.add(p)
                }
                list.add(
                    FreezeGroup(
                        id = o.optString("id", "grp_$i"),
                        name = o.optString("name", "Group ${i + 1}"),
                        packages = pkgs.distinct()
                    )
                )
            }
            list
        } catch (_: Exception) {
            mutableListOf()
        }
    }

    fun saveGroups(groups: List<FreezeGroup>) {
        val arr = JSONArray()
        groups.forEach { g ->
            val obj = JSONObject().apply {
                put("id", g.id)
                put("name", g.name)
                val pArr = JSONArray()
                g.packages.distinct().forEach { pArr.put(it) }
                put("packages", pArr)
            }
            arr.put(obj)
        }
        LocalStorageManager.getInstance()
            .setString(LocalStorageManager.PREF_FREEZE_GROUPS_JSON, arr.toString())
    }

    fun upsertGroup(name: String, packages: List<String>): FreezeGroup {
        val groups = getGroups()
        val existingIdx = groups.indexOfFirst { it.name.equals(name, ignoreCase = true) }
        val group = if (existingIdx >= 0) {
            val merged = (groups[existingIdx].packages + packages).distinct()
            val updated = groups[existingIdx].copy(packages = merged)
            groups[existingIdx] = updated
            updated
        } else {
            val created = FreezeGroup("grp_${System.currentTimeMillis()}", name.trim(), packages.distinct())
            groups.add(created)
            created
        }
        saveGroups(groups)
        AuditLogManager.log("GROUP", "WORK", "-", "Saved group '${group.name}' (${group.packages.size} apps)")
        return group
    }

    fun deleteGroup(id: String) {
        val groups = getGroups().filterNot { it.id == id }
        saveGroups(groups)
    }

    fun findByName(name: String): FreezeGroup? =
        getGroups().firstOrNull { it.name.equals(name, ignoreCase = true) }
}
