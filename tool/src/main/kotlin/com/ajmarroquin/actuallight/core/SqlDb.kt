package com.ajmarroquin.actuallight.core

/**
 * The little bit of SQLite the core needs. On the phone this is android.database.sqlite; in the
 * JVM tests it is sqlite-jdbc. Values are Long, Double, String, ByteArray or null.
 */
interface SqlDb : AutoCloseable {
    /** Query arguments must not be null. */
    fun query(sql: String, vararg args: Any): List<Map<String, Any?>>

    fun exec(sql: String, vararg args: Any?)

    fun <T> transaction(block: () -> T): T
}

fun SqlDb.first(sql: String, vararg args: Any): Map<String, Any?>? = query(sql, *args).firstOrNull()

/** True when an SQLite error means a table or column this version doesn't know about. */
fun isMissingSchemaError(e: Exception): Boolean {
    val m = e.message ?: return false
    return m.contains("no such table") ||
        m.contains("no such column") ||
        m.contains("has no column named")
}

internal fun Any?.asLong(): Long? =
    when (this) {
        null -> null
        is Long -> this
        is Int -> toLong()
        is Double -> toLong()
        is String -> toLongOrNull() ?: toDoubleOrNull()?.toLong()
        else -> null
    }

internal fun Any?.asText(): String? =
    when (this) {
        null -> null
        is ByteArray -> toString(Charsets.UTF_8)
        else -> toString()
    }
