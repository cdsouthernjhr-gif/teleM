package com.smartiptv.multiplayer.data.repo

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Header maps stored as compact JSON strings in Room. */
object HeaderJson {
    private val json = Json { ignoreUnknownKeys = true }

    fun encode(m: Map<String, String>): String =
        if (m.isEmpty()) "" else JsonObject(m.mapValues { JsonPrimitive(it.value) }).toString()

    fun decode(s: String): Map<String, String> {
        if (s.isBlank()) return emptyMap()
        return try {
            (json.parseToJsonElement(s) as? JsonObject)?.mapValues { (it.value as? JsonPrimitive)?.contentOrNull.orEmpty() } ?: emptyMap()
        } catch (_: Exception) { emptyMap() }
    }
}
