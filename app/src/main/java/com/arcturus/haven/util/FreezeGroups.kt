package com.arcturus.haven.util

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

object FreezeGroups {
    data class Group(val id: String, val name: String?, val enabled: Boolean, val packages: Set<String>)

    private const val KEY = "freeze_groups_v1"
    private const val LEGACY_KEY = "auto_freeze_list_work_profile"
    private val storage get() = LocalStorageManager.getInstance()
    private var lastEncoding: String? = null
    private var lastGroups = emptyList<Group>()

    @Synchronized
    fun read(): List<Group> {
        val saved = storage.getString(KEY)
        if (saved == null) {
            val legacy = storage.getString(LEGACY_KEY).orEmpty().split(',').filter(String::isNotBlank).toSet()
            if (legacy.isEmpty()) return emptyList()
            val migrated = listOf(Group("default", null, true, legacy))
            save(migrated)
            return migrated
        }
        if (saved == lastEncoding) return lastGroups
        val decoded = runCatching {
            val groups = JSONArray(saved)
            List(groups.length()) { index ->
                val group = groups.getJSONObject(index)
                val apps = group.getJSONArray("packages")
                Group(group.getString("id"), group.optString("name").ifEmpty { null },
                    group.getBoolean("enabled"), List(apps.length(), apps::getString).toSet())
            }
        }.getOrDefault(emptyList())
        lastGroups = decoded
        lastEncoding = saved
        return decoded
    }

    internal fun enabledPackages(groups: List<Group>): Set<String> =
        groups.asSequence().filter(Group::enabled).flatMap { it.packages.asSequence() }.toSet()

    @JvmStatic
    fun enabledPackages(): Set<String> = enabledPackages(read())

    @JvmStatic
    @Synchronized
    fun addApp(packageName: String) {
        val groups = read()
        val target = groups.firstOrNull(Group::enabled)
        save(if (target == null) groups + Group(UUID.randomUUID().toString(), null, true, setOf(packageName))
            else groups.map { if (it.id == target.id) it.copy(packages = it.packages + packageName) else it })
    }

    @JvmStatic
    @Synchronized
    fun removeApp(packageName: String, onlyEnabled: Boolean) {
        save(read().map { group ->
            if (!onlyEnabled || group.enabled) group.copy(packages = group.packages - packageName) else group
        })
    }

    @Synchronized
    fun create(name: String) = save(read() + Group(UUID.randomUUID().toString(), name, true, emptySet()))

    @Synchronized
    fun update(id: String, beforeSave: (Set<String>) -> Boolean, transform: (Group) -> Group?): Boolean {
        val original = read()
        val updated = original.mapNotNull { if (it.id == id) transform(it) else it }
        val removed = enabledPackages(original) - enabledPackages(updated)
        if (removed.isNotEmpty() && !beforeSave(removed)) return false
        if (original != updated) save(updated)
        return true
    }

    private fun save(groups: List<Group>) {
        val encoded = JSONArray()
        groups.forEach { group ->
            encoded.put(JSONObject().put("id", group.id).put("name", group.name.orEmpty())
                .put("enabled", group.enabled).put("packages", JSONArray(group.packages)))
        }
        val updated = encoded.toString()
        storage.setString(KEY, updated)
        lastEncoding = updated
        lastGroups = groups
    }
}
