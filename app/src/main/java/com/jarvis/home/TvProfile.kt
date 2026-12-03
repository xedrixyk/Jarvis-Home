package com.jarvis.home

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** One TV you've saved: a name you gave it, the WiFi network it's
 * auto-detected on, and how to reach it. */
data class TvProfile(
    val label: String,
    val ssid: String,
    val ip: String,
    val mac: String?,
)

/** Keeps the list of saved TVs in SharedPreferences as plain JSON - there's
 * only ever going to be a handful of these, so a full database would be
 * overkill. Each TV is keyed by the WiFi network it's on, which is what
 * lets the app tell them apart automatically. */
object TvProfileStore {

    private const val PREFS_NAME = "jarvis_home"
    private const val KEY_PROFILES = "tv_profiles"

    fun load(context: Context): List<TvProfile> {
        val raw = prefs(context).getString(KEY_PROFILES, null) ?: return emptyList()
        return try {
            val array = JSONArray(raw)
            (0 until array.length()).map { index ->
                val obj = array.getJSONObject(index)
                TvProfile(
                    label = obj.getString("label"),
                    ssid = obj.getString("ssid"),
                    ip = obj.getString("ip"),
                    mac = obj.optString("mac").takeIf { it.isNotBlank() },
                )
            }
        } catch (error: Exception) {
            // A corrupted save shouldn't crash the app - just treat it as
            // if nothing had been saved yet.
            emptyList()
        }
    }

    fun save(context: Context, profiles: List<TvProfile>) {
        val array = JSONArray()
        for (profile in profiles) {
            val obj = JSONObject()
            obj.put("label", profile.label)
            obj.put("ssid", profile.ssid)
            obj.put("ip", profile.ip)
            obj.put("mac", profile.mac ?: "")
            array.put(obj)
        }
        prefs(context).edit().putString(KEY_PROFILES, array.toString()).apply()
    }

    /** Adds a new TV, or replaces the one already saved for the same WiFi
     * network - so saving again from the same house updates it instead of
     * piling up duplicates. */
    fun upsert(context: Context, profile: TvProfile) {
        val profiles = load(context).filterNot { it.ssid == profile.ssid }.toMutableList()
        profiles.add(profile)
        save(context, profiles)
    }

    fun remove(context: Context, ssid: String) {
        save(context, load(context).filterNot { it.ssid == ssid })
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
}
