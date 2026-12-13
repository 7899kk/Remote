@file:Suppress("DEPRECATION")

package dev.signal.remote.storage

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import dev.signal.remote.protocol.Credentials
import dev.signal.remote.protocol.TvDevice
import dev.signal.remote.protocol.TvPlatform
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

data class SavedTv(val device: TvDevice, val credentials: Credentials)

class DeviceStore(context: Context) {
    private val preferences = EncryptedSharedPreferences.create(
        context, "paired_tvs",
        MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )

    /**
     * One random id for this app install. A TV then sees the same phone after the
     * phone gets a new IP address, so the saved pairing still works.
     */
    @Synchronized
    fun installId(): String {
        preferences.getString("install_id", null)?.let { return it }
        val id = java.util.UUID.randomUUID().toString()
        preferences.edit().putString("install_id", id).commit()
        return id
    }

    @Synchronized
    fun list(): List<SavedTv> {
        val saved = JSONArray(preferences.getString("devices", "[]"))
        return List(saved.length()) { index ->
            val item = saved.getJSONObject(index)
            SavedTv(
                TvDevice(item.getString("name"), item.getString("address"), TvPlatform.valueOf(item.getString("platform"))),
                Credentials(item.optString("identity"), item.optString("fingerprint"), item.optString("token"), item.optString("clientName"))
            )
        }
    }

    @Synchronized
    fun restoreTarget(): TvDevice? {
        val id = preferences.getString("auto_connect_tv", null)
        if (id == "") return null
        return (if (id == null) list().lastOrNull() else list().firstOrNull { it.device.id == id })?.device
    }

    @Synchronized
    fun audioTarget(): TvDevice? {
        val id = preferences.getString("audio_tv", null) ?: return null
        return list().firstOrNull { it.device.id == id }?.device
    }

    @Synchronized
    fun setAudioTarget(id: String?) {
        val edit = preferences.edit()
        if (id == null) edit.remove("audio_tv") else edit.putString("audio_tv", id)
        if (!edit.commit()) throw IOException("Could not save the volume device")
    }

    @Synchronized
    fun setRestoreTarget(id: String?) {
        if (preferences.getString("auto_connect_tv", null) == (id ?: "")) return
        if (!preferences.edit().putString("auto_connect_tv", id.orEmpty()).commit()) {
            throw IOException("Could not save automatic connection settings")
        }
    }

    @Synchronized
    fun save(tv: SavedTv, restore: Boolean = false) = write(
        list().filterNot { it.device.id == tv.device.id } + tv,
        restoreId = tv.device.id.takeIf { restore }
    )

    @Synchronized
    fun forget(id: String) {
        val restoreId = if (restoreTarget()?.id == id) "" else null
        write(list().filterNot { it.device.id == id }, restoreId)
    }

    private fun write(devices: List<SavedTv>, restoreId: String?) {
        val json = JSONArray()
        devices.forEach { (device, credentials) ->
            json.put(JSONObject()
                .put("name", device.name).put("address", device.address).put("platform", device.platform.name)
                .put("identity", credentials.identity).put("fingerprint", credentials.fingerprint)
                .put("token", credentials.token).put("clientName", credentials.clientName))
        }
        val edit = preferences.edit().putString("devices", json.toString())
        if (restoreId != null) edit.putString("auto_connect_tv", restoreId)
        if (!edit.commit()) {
            throw IOException("Could not save TV settings")
        }
    }
}
