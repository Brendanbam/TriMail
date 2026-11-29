package com.trimail.data.prefs

import android.content.Context
import com.trimail.domain.model.LiveCheck
import com.trimail.domain.model.PackageStatus
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** Last status read from each package's carrier tracking page (small JSON file in app storage). */
@Singleton
class LiveTrackStore @Inject constructor(@ApplicationContext context: Context, private val json: Json) {

    @Serializable
    private data class Row(val status: String, val location: String? = null, val detail: String? = null, val checkedAt: Long, val eta: String? = null)

    // v2: results from the first reader (which could mistake USPS's step list for "Delivered") are dropped.
    private val file = File(context.filesDir, "live_tracking_v2.json").also { File(context.filesDir, "live_tracking.json").delete() }
    private val _state = MutableStateFlow(load())
    val state: StateFlow<Map<String, LiveCheck>> = _state.asStateFlow()

    private fun load(): Map<String, LiveCheck> = runCatching {
        json.decodeFromString<Map<String, Row>>(file.readText()).mapNotNull { (k, r) ->
            val st = runCatching { PackageStatus.valueOf(r.status) }.getOrNull() ?: return@mapNotNull null
            k to LiveCheck(st, r.location, r.detail, r.checkedAt, r.eta)
        }.toMap()
    }.getOrDefault(emptyMap())

    fun put(number: String, check: LiveCheck) {
        _state.update { it + (number to check) }
        val cutoff = System.currentTimeMillis() - 180L * 24 * 60 * 60 * 1000
        val rows = _state.value.filterValues { it.checkedAt > cutoff }
            .mapValues { (_, c) -> Row(c.status.name, c.location, c.detail, c.checkedAt, c.eta) }
        runCatching { file.writeText(json.encodeToString(rows)) }
    }
}
