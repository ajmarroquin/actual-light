package com.ajmarroquin.actuallight.core

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * Actual's merkle trie (packages/crdt/src/crdt/merkle.ts): a base-3 trie keyed by the minute of
 * each message, where each node holds the XOR of the hashes of the messages under it.
 */
class Merkle(var hash: Int?, val children: Array<Merkle?> = arrayOfNulls(3)) {

    fun copy(): Merkle = Merkle(hash, Array(3) { children[it]?.copy() })

    fun insert(ts: Timestamp) {
        val h = ts.hash()
        val key = (ts.millis / 1000 / 60).toString(3)
        hash = (hash ?: 0) xor h
        var node = this
        for (c in key) {
            val i = c - '0'
            val child = node.children[i] ?: Merkle(null).also { node.children[i] = it }
            child.hash = (child.hash ?: 0) xor h
            node = child
        }
    }

    /** Keeps only the newest [n] branches under every node, like Actual does after each sync. */
    fun prune(n: Int = 2): Merkle {
        if (hash == null || hash == 0) return this
        val keep = (0..2).filter { children[it] != null }.takeLast(n).toSet()
        val next = Merkle(hash)
        for (i in keep) next.children[i] = children[i]!!.prune(n)
        return next
    }

    fun toJson(): String {
        val sb = StringBuilder("{")
        var first = true
        for (i in 0..2) {
            val c = children[i] ?: continue
            if (!first) sb.append(',')
            sb.append('"').append(i).append("\":").append(c.toJson())
            first = false
        }
        if (hash != null) {
            if (!first) sb.append(',')
            sb.append("\"hash\":").append(hash)
        }
        return sb.append('}').toString()
    }

    companion object {
        fun empty() = Merkle(0)

        fun fromJson(el: JsonElement): Merkle {
            val obj = el as? JsonObject ?: return empty()
            val hash = obj["hash"]?.jsonPrimitive?.longOrNull?.toInt()
            val node = Merkle(hash)
            for (i in 0..2) obj[i.toString()]?.let { node.children[i] = fromJson(it) }
            return node
        }

        fun keyToTimestamp(key: String): Long {
            val full = key.padEnd(16, '0')
            return full.toLong(3) * 1000 * 60
        }

        /** The time from which the two tries differ, or null when they match. */
        fun diff(trie1: Merkle, trie2: Merkle): Long? {
            if (trie1.hash == trie2.hash) return null
            var node1 = trie1
            var node2 = trie2
            var k = ""
            while (true) {
                val keys = (0..2).filter { node1.children[it] != null || node2.children[it] != null }
                var diffKey: Int? = null
                for (key in keys) {
                    val n1 = node1.children[key]
                    val n2 = node2.children[key]
                    if (n1 == null || n2 == null) break
                    if (n1.hash != n2.hash) {
                        diffKey = key
                        break
                    }
                }
                if (diffKey == null) return keyToTimestamp(k)
                k += diffKey
                node1 = node1.children[diffKey] ?: empty()
                node2 = node2.children[diffKey] ?: empty()
            }
        }
    }
}
