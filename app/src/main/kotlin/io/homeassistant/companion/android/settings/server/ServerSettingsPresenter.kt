package io.homeassistant.companion.android.settings.server

import androidx.preference.PreferenceDataStore

interface ServerSettingsPresenter {
    fun init(view: ServerSettingsView, serverId: Int)
    fun getPreferenceDataStore(): PreferenceDataStore
    suspend fun deleteServer()
    fun onFinish()

    suspend fun hasMultipleServers(): Boolean
    fun updateServerName()
    fun updateUrlStatus()
    fun hasWifi(): Boolean
    fun clearSsids()

    suspend fun serverURL(): String?

    suspend fun getAllowInsecureConnection(): Boolean?
}
