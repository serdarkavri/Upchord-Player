package com.serdarkavri.upchord.data.settings

import com.serdarkavri.upchord.playback.AudioRouting
import com.serdarkavri.upchord.playback.EqLayout
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.Locale

/**
 * One output's remembered equaliser, keyed by what the output calls itself.
 *
 * [AudioRouting] ids are deliberately not used: an id lasts only as long as the
 * device stays connected, and a reconnected pair of headphones comes back with
 * a different one. Kind plus product name survives a reconnect, and two pairs
 * of the same model are the same tuning anyway.
 */
@Serializable
data class DeviceEqProfile(
    val enabled: Boolean = false,
    val mode: String = EqualizerMode.DYNAMIC.name,
    val toneX: Int = 0,
    val toneY: Int = 0,
    val focused: Boolean = false,
    val balance: Float = 0f,
    val bands: List<Float> = emptyList(),
) {
    fun modeOrDefault(): EqualizerMode =
        runCatching { EqualizerMode.valueOf(mode) }.getOrDefault(EqualizerMode.DYNAMIC)

    fun clampedBands(): List<Float> = List(EqLayout.MANUAL_COUNT) { index ->
        bands.getOrElse(index) { 0f }.coerceIn(-EqLayout.MANUAL_RANGE_DB, EqLayout.MANUAL_RANGE_DB)
    }
}

object DeviceEqProfiles {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun keyOf(kind: AudioRouting.Kind, deviceName: String): String =
        "${kind.name}|${normalize(deviceName)}"

    fun normalize(deviceName: String): String =
        deviceName.trim().lowercase(Locale.ROOT).ifBlank { DEFAULT_NAME }

    fun encode(profiles: Map<String, DeviceEqProfile>): String =
        runCatching { json.encodeToString(profiles) }.getOrDefault("{}")

    fun decode(raw: String?): Map<String, DeviceEqProfile> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching { json.decodeFromString<Map<String, DeviceEqProfile>>(raw) }
            .getOrDefault(emptyMap())
    }

    private const val DEFAULT_NAME = "default"
}
