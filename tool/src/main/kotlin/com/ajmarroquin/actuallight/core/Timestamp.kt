package com.ajmarroquin.actuallight.core

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID

/** Actual's hybrid logical clock timestamp: "2026-12-14T01:13:38.159Z-0000-8ac61749e75fb633". */
data class Timestamp(val millis: Long, val counter: Int, val node: String) {
    override fun toString(): String =
        ISO.format(Instant.ofEpochMilli(millis)) +
            "-" +
            counter.toString(16).uppercase().padStart(4, '0').takeLast(4) +
            "-" +
            node.padStart(16, '0').takeLast(16)

    fun hash(): Int = Murmur3.hash(toString())

    companion object {
        private val ISO: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)

        const val MAX_COUNTER = 0xFFFF
        const val MAX_DRIFT_MS = 5 * 60 * 1000L

        fun parse(s: String): Timestamp? {
            val parts = s.split('-')
            if (parts.size != 5) return null
            val millis =
                try {
                    Instant.parse(parts.subList(0, 3).joinToString("-")).toEpochMilli()
                } catch (e: Exception) {
                    return null
                }
            val counter = parts[3].toIntOrNull(16) ?: return null
            val node = parts[4]
            if (millis < 0 || counter > MAX_COUNTER || node.length > 16) return null
            return Timestamp(millis, counter, node)
        }

        /** The "since" form of a time: any node, counter 0. */
        fun since(millis: Long) = Timestamp(millis, 0, "0").toString()

        fun makeClientId(): String = UUID.randomUUID().toString().replace("-", "").takeLast(16)
    }
}

class ClockDriftException(msg: String) : Exception(msg)

/** The local clock plus the merkle trie of every message this database has seen. */
class Clock(var millis: Long, var counter: Int, var node: String, var merkle: Merkle) {
    val timestamp: Timestamp
        get() = Timestamp(millis, counter, node)

    /** A new timestamp for a local change. */
    fun send(now: Long = System.currentTimeMillis()): Timestamp {
        val lNew = maxOf(millis, now)
        val cNew = if (millis == lNew) counter + 1 else 0
        if (lNew - now > Timestamp.MAX_DRIFT_MS) throw ClockDriftException("clock drift")
        if (cNew > Timestamp.MAX_COUNTER) throw IllegalStateException("timestamp counter overflow")
        millis = lNew
        counter = cNew
        return timestamp
    }

    /** Advance the clock past a timestamp received from elsewhere. */
    fun recv(msg: Timestamp, now: Long = System.currentTimeMillis()) {
        if (msg.millis - now > Timestamp.MAX_DRIFT_MS) throw ClockDriftException("clock drift")
        val lOld = millis
        val cOld = counter
        val lNew = maxOf(lOld, now, msg.millis)
        val cNew =
            when {
                lNew == lOld && lNew == msg.millis -> maxOf(cOld, msg.counter) + 1
                lNew == lOld -> cOld + 1
                lNew == msg.millis -> msg.counter + 1
                else -> 0
            }
        if (lNew - now > Timestamp.MAX_DRIFT_MS) throw ClockDriftException("clock drift")
        if (cNew > Timestamp.MAX_COUNTER) throw IllegalStateException("timestamp counter overflow")
        millis = lNew
        counter = cNew
    }

    fun serialize(): String =
        "{\"timestamp\":\"" + timestamp.toString() + "\",\"merkle\":" + merkle.toJson() + "}"

    companion object {
        fun deserialize(s: String?): Clock {
            val obj =
                try {
                    s?.let { Json.parseObject(it) }
                } catch (e: Exception) {
                    null
                }
            val ts =
                obj?.get("timestamp")?.let { Json.str(it) }?.let { Timestamp.parse(it) }
                    ?: Timestamp(0, 0, Timestamp.makeClientId())
            val merkle = obj?.get("merkle")?.let { Merkle.fromJson(it) } ?: Merkle.empty()
            return Clock(ts.millis, ts.counter, ts.node, merkle)
        }
    }
}
