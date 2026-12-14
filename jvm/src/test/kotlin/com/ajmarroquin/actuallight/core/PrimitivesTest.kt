package com.ajmarroquin.actuallight.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PrimitivesTest {
    @Test
    fun murmurMatchesNpm() {
        // Values from the murmurhash npm package's v3(), as signed 32-bit ints.
        assertEquals(613153351, Murmur3.hash("hello"))
        assertEquals(3059063162L.toInt(), Murmur3.hash("2026-12-14T01:13:38.159Z-0000-8ac61749e75fb633"))
    }

    @Test
    fun timestampRoundTrip() {
        val s = "2026-12-14T01:13:38.159Z-00A1-8ac61749e75fb633"
        val t = Timestamp.parse(s)!!
        assertEquals(161, t.counter)
        assertEquals(s, t.toString())
        assertEquals("1970-01-01T00:00:00.000Z-0000-0000000000000000", Timestamp.since(0))
        assertNull(Timestamp.parse("nope"))
    }

    @Test
    fun valuesRoundTrip() {
        assertEquals("0:", Values.serialize(null))
        assertEquals("N:-2599", Values.serialize(-2599L))
        assertEquals("S:Bistro", Values.serialize("Bistro"))
        assertEquals(-2599L, Values.deserialize("N:-2599"))
        assertEquals("a:b", Values.deserialize("S:a:b"))
        assertNull(Values.deserialize("0:"))
    }

    @Test
    fun merkleDiff() {
        val a = Merkle.empty()
        val b = Merkle.empty()
        val t1 = Timestamp.parse("2026-12-14T01:13:38.159Z-0000-8ac61749e75fb633")!!
        val t2 = Timestamp.parse("2026-12-14T03:00:00.000Z-0000-8ac61749e75fb633")!!
        a.insert(t1); b.insert(t1)
        assertNull(Merkle.diff(a, b))
        a.insert(t2)
        val d = Merkle.diff(a, b)!!
        // The diff points at or before the minute of the differing message.
        assert(d <= t2.millis) { "diff $d after ${t2.millis}" }
        val json = Merkle.fromJson(Json.parse(a.toJson()))
        assertNull(Merkle.diff(a, json))
    }

    @Test
    fun protoRoundTrip() {
        val m = CellMessage("transactions", "abc", "amount", "N:-100")
        assertEquals(m, Proto.decodeMessage(Proto.encodeMessage(m)))
    }

    @Test
    fun pbkdf2MatchesJdk() {
        val ours = BudgetKey.pbkdf2Sha512("correct horse".toByteArray(), "salt".toByteArray(), 1000, 32)
        val spec = javax.crypto.spec.PBEKeySpec("correct horse".toCharArray(), "salt".toByteArray(), 1000, 256)
        val jdk = javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA512").generateSecret(spec).encoded
        assertEquals(jdk.toList(), ours.toList())
    }
}
