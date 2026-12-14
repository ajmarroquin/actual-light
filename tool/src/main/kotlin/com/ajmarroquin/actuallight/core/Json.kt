package com.ajmarroquin.actuallight.core

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull

/** Small helpers over kotlinx-serialization's JSON tree, so no reflection or codegen is needed. */
object Json {
    private val parser = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

    fun parse(s: String): JsonElement = parser.parseToJsonElement(s)

    fun parseObject(s: String): JsonObject = parse(s) as JsonObject

    fun str(e: JsonElement?): String? =
        (e as? JsonPrimitive)?.takeIf { it !is JsonNull && it.isString }?.content
            ?: (e as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content

    fun long(e: JsonElement?): Long? = (e as? JsonPrimitive)?.longOrNull

    fun bool(e: JsonElement?): Boolean? = (e as? JsonPrimitive)?.booleanOrNull

    fun obj(e: JsonElement?): JsonObject? = e as? JsonObject

    fun quote(s: String): String = JsonPrimitive(s).toString()
}
