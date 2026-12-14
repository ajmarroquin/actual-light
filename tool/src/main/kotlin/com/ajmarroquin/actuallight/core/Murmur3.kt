package com.ajmarroquin.actuallight.core

/** MurmurHash3 x86 32-bit, seed 0, over UTF-8 bytes: the same as the murmurhash npm "v3". */
object Murmur3 {
    fun hash(s: String): Int {
        val data = s.toByteArray(Charsets.UTF_8)
        val c1 = 0xcc9e2d51.toInt()
        val c2 = 0x1b873593
        var h1 = 0
        val nblocks = data.size / 4
        for (i in 0 until nblocks) {
            val o = i * 4
            var k1 =
                (data[o].toInt() and 0xff) or
                    ((data[o + 1].toInt() and 0xff) shl 8) or
                    ((data[o + 2].toInt() and 0xff) shl 16) or
                    ((data[o + 3].toInt() and 0xff) shl 24)
            k1 *= c1
            k1 = Integer.rotateLeft(k1, 15)
            k1 *= c2
            h1 = h1 xor k1
            h1 = Integer.rotateLeft(h1, 13)
            h1 = h1 * 5 + 0xe6546b64.toInt()
        }
        val tail = nblocks * 4
        var k1 = 0
        val rem = data.size and 3
        if (rem >= 3) k1 = k1 xor ((data[tail + 2].toInt() and 0xff) shl 16)
        if (rem >= 2) k1 = k1 xor ((data[tail + 1].toInt() and 0xff) shl 8)
        if (rem >= 1) {
            k1 = k1 xor (data[tail].toInt() and 0xff)
            k1 *= c1
            k1 = Integer.rotateLeft(k1, 15)
            k1 *= c2
            h1 = h1 xor k1
        }
        h1 = h1 xor data.size
        h1 = h1 xor (h1 ushr 16)
        h1 *= 0x85ebca6b.toInt()
        h1 = h1 xor (h1 ushr 13)
        h1 *= 0xc2b2ae35.toInt()
        h1 = h1 xor (h1 ushr 16)
        return h1
    }
}
