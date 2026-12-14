package com.ajmarroquin.actuallight.core

import java.io.ByteArrayOutputStream

/** One change to one cell of the budget database, as Actual syncs it. */
data class CellMessage(
    val dataset: String,
    val row: String,
    val column: String,
    /** Serialized value: "0:" for null, "N:<number>", "S:<string>". */
    val value: String,
)

data class Envelope(val timestamp: String, val isEncrypted: Boolean, val content: ByteArray)

data class EncryptedData(val iv: ByteArray, val authTag: ByteArray, val data: ByteArray)

/**
 * A small hand-written protobuf codec for the handful of messages Actual's sync protocol uses
 * (packages/crdt/src/proto/sync.proto).
 */
object Proto {
    private class Writer {
        val out = ByteArrayOutputStream()

        fun varint(value: Long) {
            var v = value
            while (true) {
                if (v and 0x7FL.inv() == 0L) {
                    out.write(v.toInt())
                    return
                }
                out.write(((v and 0x7F) or 0x80).toInt())
                v = v ushr 7
            }
        }

        fun bytes(field: Int, b: ByteArray) {
            if (b.isEmpty()) return
            varint(((field shl 3) or 2).toLong())
            varint(b.size.toLong())
            out.write(b)
        }

        fun string(field: Int, s: String) = bytes(field, s.toByteArray(Charsets.UTF_8))

        fun bool(field: Int, b: Boolean) {
            if (!b) return
            varint((field shl 3).toLong())
            varint(1)
        }

        fun toByteArray(): ByteArray = out.toByteArray()
    }

    private class Reader(private val buf: ByteArray) {
        private var pos = 0

        fun hasMore() = pos < buf.size

        fun varint(): Long {
            var result = 0L
            var shift = 0
            while (true) {
                require(pos < buf.size) { "truncated varint" }
                val b = buf[pos++].toInt() and 0xFF
                result = result or ((b and 0x7F).toLong() shl shift)
                if (b and 0x80 == 0) return result
                shift += 7
                require(shift < 64) { "varint too long" }
            }
        }

        fun bytes(): ByteArray {
            val len = varint().toInt()
            require(len >= 0 && pos + len <= buf.size) { "truncated field" }
            val out = buf.copyOfRange(pos, pos + len)
            pos += len
            return out
        }

        fun skip(wire: Int) {
            when (wire) {
                0 -> varint()
                1 -> pos += 8
                2 -> bytes()
                5 -> pos += 4
                else -> error("unsupported wire type $wire")
            }
        }

        /** Reads fields, calling [onField] with (field number, wire type). */
        inline fun forEachField(onField: (Int, Int) -> Unit) {
            while (hasMore()) {
                val tag = varint().toInt()
                onField(tag ushr 3, tag and 7)
            }
        }
    }

    fun encodeMessage(m: CellMessage): ByteArray =
        Writer()
            .apply {
                string(1, m.dataset)
                string(2, m.row)
                string(3, m.column)
                string(4, m.value)
            }
            .toByteArray()

    fun decodeMessage(b: ByteArray): CellMessage {
        var dataset = ""
        var row = ""
        var column = ""
        var value = ""
        val r = Reader(b)
        r.forEachField { field, wire ->
            when {
                field == 1 && wire == 2 -> dataset = r.bytes().toString(Charsets.UTF_8)
                field == 2 && wire == 2 -> row = r.bytes().toString(Charsets.UTF_8)
                field == 3 && wire == 2 -> column = r.bytes().toString(Charsets.UTF_8)
                field == 4 && wire == 2 -> value = r.bytes().toString(Charsets.UTF_8)
                else -> r.skip(wire)
            }
        }
        return CellMessage(dataset, row, column, value)
    }

    fun encodeEncryptedData(e: EncryptedData): ByteArray =
        Writer()
            .apply {
                bytes(1, e.iv)
                bytes(2, e.authTag)
                bytes(3, e.data)
            }
            .toByteArray()

    fun decodeEncryptedData(b: ByteArray): EncryptedData {
        var iv = ByteArray(0)
        var tag = ByteArray(0)
        var data = ByteArray(0)
        val r = Reader(b)
        r.forEachField { field, wire ->
            when {
                field == 1 && wire == 2 -> iv = r.bytes()
                field == 2 && wire == 2 -> tag = r.bytes()
                field == 3 && wire == 2 -> data = r.bytes()
                else -> r.skip(wire)
            }
        }
        return EncryptedData(iv, tag, data)
    }

    private fun encodeEnvelope(e: Envelope): ByteArray =
        Writer()
            .apply {
                string(1, e.timestamp)
                bool(2, e.isEncrypted)
                bytes(3, e.content)
            }
            .toByteArray()

    private fun decodeEnvelope(b: ByteArray): Envelope {
        var ts = ""
        var enc = false
        var content = ByteArray(0)
        val r = Reader(b)
        r.forEachField { field, wire ->
            when {
                field == 1 && wire == 2 -> ts = r.bytes().toString(Charsets.UTF_8)
                field == 2 && wire == 0 -> enc = r.varint() != 0L
                field == 3 && wire == 2 -> content = r.bytes()
                else -> r.skip(wire)
            }
        }
        return Envelope(ts, enc, content)
    }

    fun encodeSyncRequest(
        messages: List<Envelope>,
        fileId: String,
        groupId: String,
        keyId: String,
        since: String,
    ): ByteArray =
        Writer()
            .apply {
                for (m in messages) bytes(1, encodeEnvelope(m))
                string(2, fileId)
                string(3, groupId)
                string(5, keyId)
                string(6, since)
            }
            .toByteArray()

    /** Returns the envelopes and the server's merkle trie as a JSON string. */
    fun decodeSyncResponse(b: ByteArray): Pair<List<Envelope>, String> {
        val messages = mutableListOf<Envelope>()
        var merkle = ""
        val r = Reader(b)
        r.forEachField { field, wire ->
            when {
                field == 1 && wire == 2 -> messages += decodeEnvelope(r.bytes())
                field == 2 && wire == 2 -> merkle = r.bytes().toString(Charsets.UTF_8)
                else -> r.skip(wire)
            }
        }
        return messages to merkle
    }
}
