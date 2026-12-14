package com.ajmarroquin.actuallight.core

import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class WrongPasswordException : Exception("The encryption password is not right")

/** A budget's encryption key: AES-256-GCM, derived from the user's password as Actual does. */
class BudgetKey(val id: String, val raw: ByteArray) {

    fun encrypt(plain: ByteArray): EncryptedData {
        val iv = ByteArray(12).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(raw, "AES"), GCMParameterSpec(128, iv))
        val out = cipher.doFinal(plain)
        return EncryptedData(
            iv = iv,
            authTag = out.copyOfRange(out.size - 16, out.size),
            data = out.copyOfRange(0, out.size - 16),
        )
    }

    fun decrypt(e: EncryptedData): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(raw, "AES"), GCMParameterSpec(128, e.iv))
        return cipher.doFinal(e.data + e.authTag)
    }

    companion object {
        private val random = SecureRandom()

        const val LEGACY_ITERATIONS = 10_000
        const val MAX_ITERATIONS = 10_000_000

        /**
         * Derives the key from the password, using the salt and key test the server gives for the
         * budget (POST /sync/user-get-key), and checks it by decrypting the test.
         */
        fun derive(password: String, keyId: String, salt: String, testJson: String): BudgetKey {
            val test = Json.parseObject(testJson)
            val kdf = Json.obj(test["kdf"])
            val iterations =
                if (kdf == null) LEGACY_ITERATIONS
                else {
                    require(Json.str(kdf["algorithm"]) == "pbkdf2-sha512") {
                        "This budget uses a key format Actual Light doesn't know yet"
                    }
                    val n = Json.long(kdf["iterations"]) ?: error("Missing key iterations")
                    require(n in LEGACY_ITERATIONS..MAX_ITERATIONS) { "Unexpected key iterations" }
                    n.toInt()
                }
            val raw =
                pbkdf2Sha512(
                    password.toByteArray(Charsets.UTF_8),
                    salt.toByteArray(Charsets.UTF_8),
                    iterations,
                    32,
                )
            val key = BudgetKey(keyId, raw)
            val meta = Json.obj(test["meta"]) ?: error("Bad key test")
            val b64 = Base64.getDecoder()
            try {
                key.decrypt(
                    EncryptedData(
                        iv = b64.decode(Json.str(meta["iv"])),
                        authTag = b64.decode(Json.str(meta["authTag"])),
                        data = b64.decode(Json.str(test["value"])),
                    )
                )
            } catch (e: javax.crypto.AEADBadTagException) {
                throw WrongPasswordException()
            }
            return key
        }

        /** PBKDF2-HMAC-SHA512 over raw bytes, so the password's UTF-8 bytes are used exactly. */
        fun pbkdf2Sha512(password: ByteArray, salt: ByteArray, iterations: Int, length: Int): ByteArray {
            val mac = Mac.getInstance("HmacSHA512")
            // An empty HMAC key is legal in PBKDF2 but SecretKeySpec refuses it; HMAC pads keys
            // with zeros, so a single zero byte gives the same result.
            mac.init(SecretKeySpec(password.takeIf { it.isNotEmpty() } ?: ByteArray(1), "HmacSHA512"))
            val hLen = mac.macLength
            val out = ByteArray(length)
            var block = 1
            var offset = 0
            while (offset < length) {
                mac.update(salt)
                mac.update(byteArrayOf((block ushr 24).toByte(), (block ushr 16).toByte(), (block ushr 8).toByte(), block.toByte()))
                var u = mac.doFinal()
                val t = u.copyOf()
                for (i in 1 until iterations) {
                    u = mac.doFinal(u)
                    for (j in t.indices) t[j] = (t[j].toInt() xor u[j].toInt()).toByte()
                }
                val n = minOf(hLen, length - offset)
                System.arraycopy(t, 0, out, offset, n)
                offset += n
                block++
            }
            return out
        }
    }
}
