package dev.nasawa.configlauncher.card

import dev.nasawa.configlauncher.config.Bindings
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/** Shared test data for the card renderer's pure layer. The clock is always pinned: tests never read the real one. */
object CardFixtures {
    val ZONE: ZoneId = ZoneId.of("America/Denver")
    /** 2026-10-19 09:00 in Denver. */
    val NOW: Instant = Instant.parse("2026-10-19T15:00:00Z")

    fun env(data: String? = null, now: Instant = NOW, is24: Boolean = true) = Bindings.Env(
        now = now, zone = ZONE, locale = Locale.US, is24Hour = is24,
        data = data?.let { Json.parseToJsonElement(it) as JsonObject },
    )

    /** An element from `test-fixtures/configs/valid/<file>.json` `elements[]` by id. */
    fun card(file: String, id: String): JsonObject {
        val root = File(System.getProperty("repoRoot"), "test-fixtures/configs/valid/$file.json")
        val els = Json.parseToJsonElement(root.readText()).jsonObject["elements"] as JsonArray
        return els.map { it.jsonObject }.first { (it["id"] as kotlinx.serialization.json.JsonPrimitive).content == id }
    }

    fun spec(json: String): CardSpec.Spec = CardSpec.parse(Json.parseToJsonElement(json).jsonObject)!!

    const val USAGE_DATA = """{"updatedAt":"2026-10-19T08:38:00-06:00","state":"idle","ctx":79.4,"five_hour":12,"seven_day":80,"started_at":"2026-10-19T08:47:00-06:00"}"""
}
