package org.lizardapps.sat.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

object SatnogsParser {
    /** Answer of https://db.satnogs.org/api/transmitters/?format=json . Entries without frequencies or with errors are skipped. */
    fun parse(json: String): List<Transmitter> {
        val root = try {
            Json.parseToJsonElement(json.removePrefix("\uFEFF"))
        } catch (e: IllegalArgumentException) {
            return emptyList()
        } catch (e: StackOverflowError) {
            return emptyList()
        }
        return (root as? JsonArray)?.mapNotNull { (it as? JsonObject)?.let(::transmitter) }.orEmpty()
    }

    private fun transmitter(o: JsonObject): Transmitter? {
        fun text(key: String) = (o[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content
        fun hz(key: String) = text(key)?.toDoubleOrNull()?.takeIf { it > 0 }?.toLong()

        val id = text("uuid") ?: return null
        val noradId = text("norad_cat_id")?.toIntOrNull() ?: return null
        val downlink = hz("downlink_low")
        val uplink = hz("uplink_low")
        if (downlink == null && uplink == null) return null
        return Transmitter(
            id = id,
            noradId = noradId,
            description = text("description").orEmpty(),
            downlinkLow = downlink,
            downlinkHigh = hz("downlink_high"),
            uplinkLow = uplink,
            uplinkHigh = hz("uplink_high"),
            mode = text("mode").orEmpty(),
            uplinkMode = text("uplink_mode").orEmpty(),
            baud = text("baud")?.toDoubleOrNull()?.takeIf { it > 0 },
            inverting = text("invert") == "true",
            alive = text("alive") != "false" && text("status").let { it == null || it == "active" },
        )
    }
}
