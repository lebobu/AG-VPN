package com.simplevpn.xray

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

class ProfileStore(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getProfiles(): List<VlessProfile> {
        val raw = prefs.getString(KEY_PROFILES, null) ?: return emptyList()
        val list = mutableListOf<VlessProfile>()
        try {
            val array = JSONArray(raw)
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                val uri = obj.optString("rawUri")
                val id = obj.optString("id")
                val latency = if (obj.has("latencyMs") && !obj.isNull("latencyMs")) {
                    obj.getLong("latencyMs")
                } else {
                    null
                }
                val parsed = VlessParser.parse(uri, existingId = id.ifBlank { null })
                if (parsed is VlessParser.ParseResult.Success) {
                    list.add(parsed.profile.copy(latencyMs = latency))
                }
            }
        } catch (_: Exception) {
            return emptyList()
        }
        return list
    }

    fun saveProfiles(profiles: List<VlessProfile>) {
        val array = JSONArray()
        profiles.forEach { profile ->
            val obj = JSONObject()
                .put("id", profile.id)
                .put("rawUri", profile.rawUri)
            if (profile.latencyMs != null) {
                obj.put("latencyMs", profile.latencyMs)
            }
            array.put(obj)
        }
        prefs.edit().putString(KEY_PROFILES, array.toString()).apply()
    }

    fun addProfile(profile: VlessProfile): List<VlessProfile> {
        val current = getProfiles().toMutableList()
        current.add(0, profile)
        saveProfiles(current)
        setSelectedProfileId(profile.id)
        return current
    }

    fun deleteProfile(id: String): List<VlessProfile> {
        val updated = getProfiles().filterNot { it.id == id }
        saveProfiles(updated)
        if (getSelectedProfileId() == id) {
            setSelectedProfileId(updated.firstOrNull()?.id)
        }
        return updated
    }

    fun updateLatency(id: String, latencyMs: Long?): List<VlessProfile> {
        val updated = getProfiles().map {
            if (it.id == id) it.copy(latencyMs = latencyMs) else it
        }
        saveProfiles(updated)
        return updated
    }

    fun getSelectedProfileId(): String? {
        return prefs.getString(KEY_SELECTED_ID, null)
    }

    fun setSelectedProfileId(id: String?) {
        prefs.edit().putString(KEY_SELECTED_ID, id).apply()
    }

    fun getSelectedProfile(): VlessProfile? {
        val profiles = getProfiles()
        val selectedId = getSelectedProfileId()
        return profiles.firstOrNull { it.id == selectedId } ?: profiles.firstOrNull()
    }

    companion object {
        private const val PREFS_NAME = "xray_simple_vpn_prefs"
        private const val KEY_PROFILES = "profiles_json"
        private const val KEY_SELECTED_ID = "selected_profile_id"
    }
}
