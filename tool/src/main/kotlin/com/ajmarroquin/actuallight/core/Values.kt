package com.ajmarroquin.actuallight.core

/** A value written in a format newer than this app understands. It is kept but not applied. */
data class UnknownValue(val raw: String)

/** Actual's cell value format (loot-core/src/server/sync/serialization.ts). */
object Values {
    fun serialize(v: Any?): String =
        when (v) {
            null -> "0:"
            is Boolean -> "N:" + (if (v) 1 else 0)
            is Int, is Long -> "N:$v"
            is Double ->
                if (v == Math.floor(v) && !v.isInfinite() && Math.abs(v) < 1e15) "N:" + v.toLong()
                else "N:$v"
            is String -> "S:$v"
            is UnknownValue -> v.raw
            else -> error("Can't sync a value of type ${v::class.simpleName}")
        }

    fun deserialize(s: String): Any? {
        if (s.length < 2 || s[1] != ':') return UnknownValue(s)
        val rest = s.substring(2)
        return when (s[0]) {
            '0' -> null
            'N' -> {
                val d = rest.toDoubleOrNull() ?: return UnknownValue(s)
                if (d == Math.floor(d) && !d.isInfinite() && Math.abs(d) < 9e15) d.toLong() else d
            }
            'S' -> rest
            else -> UnknownValue(s)
        }
    }
}
