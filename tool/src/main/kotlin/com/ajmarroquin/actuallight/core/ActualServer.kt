package com.ajmarroquin.actuallight.core

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64
import kotlinx.serialization.json.JsonObject

/** A problem the server reported, with its reason code (for example "unauthorized"). */
class ServerException(val status: Int, val reason: String) :
    IOException("Server said $status: $reason")

data class RemoteBudget(
    val fileId: String,
    val groupId: String?,
    val name: String,
    val encryptKeyId: String?,
)

data class RemoteFileInfo(
    val fileId: String,
    val groupId: String?,
    val name: String,
    val encryptKeyId: String?,
    /** iv and authTag (base64) when the file is encrypted. */
    val encryptIv: String?,
    val encryptAuthTag: String?,
)

data class KeyInfo(val id: String, val salt: String, val test: String?)

/**
 * Talks to an Actual sync server directly. [token] is either a session token from [login] or a
 * budget-scoped API key (starts with "actual_"); the server accepts both on the sync endpoints.
 */
class ActualServer(baseUrl: String, var token: String? = null) {
    val baseUrl: String = baseUrl.trim().trimEnd('/')

    var connectTimeoutMs = 15_000
    var readTimeoutMs = 60_000

    private fun open(path: String, method: String): HttpURLConnection {
        val c = URL(baseUrl + path).openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = connectTimeoutMs
        c.readTimeout = readTimeoutMs
        c.instanceFollowRedirects = true
        token?.let { c.setRequestProperty("X-ACTUAL-TOKEN", it) }
        return c
    }

    private fun readBody(c: HttpURLConnection): ByteArray {
        val status = c.responseCode
        val stream = if (status >= 400) c.errorStream else c.inputStream
        val bytes = stream?.use { it.readBytes() } ?: ByteArray(0)
        if (status >= 400) {
            val text = bytes.toString(Charsets.UTF_8)
            val reason =
                try {
                    Json.str(Json.parseObject(text)["reason"]) ?: text
                } catch (e: Exception) {
                    text
                }
            throw ServerException(status, reason.take(200))
        }
        return bytes
    }

    private fun jsonData(bytes: ByteArray): kotlinx.serialization.json.JsonElement? {
        val obj = Json.parseObject(bytes.toString(Charsets.UTF_8))
        if (Json.str(obj["status"]) == "error") {
            throw ServerException(200, Json.str(obj["reason"]) ?: "error")
        }
        return obj["data"]
    }

    private fun postJson(path: String, body: String, extra: Map<String, String> = emptyMap()): ByteArray {
        val c = open(path, "POST")
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        extra.forEach { (k, v) -> c.setRequestProperty(k, v) }
        c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        return readBody(c)
    }

    private fun get(path: String, headers: Map<String, String> = emptyMap()): ByteArray {
        val c = open(path, "GET")
        headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
        return readBody(c)
    }

    /** Server version, which also checks that the address points at an Actual server. */
    fun info(): String? {
        val obj = Json.parseObject(get("/info").toString(Charsets.UTF_8))
        return Json.obj(obj["build"])?.let { Json.str(it["version"]) }
    }

    /** Signs in with the server password and keeps the session token. */
    fun login(password: String): String {
        val body = "{\"loginMethod\":\"password\",\"password\":" + Json.quote(password) + "}"
        val data = Json.obj(jsonData(postJson("/account/login", body)))
        val t = data?.let { Json.str(it["token"]) } ?: throw ServerException(401, "invalid-password")
        token = t
        return t
    }

    fun listBudgets(): List<RemoteBudget> {
        val data = jsonData(get("/sync/list-user-files")) as? kotlinx.serialization.json.JsonArray
            ?: return emptyList()
        return data.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            if (Json.bool(o["deleted"]) == true || Json.long(o["deleted"]) == 1L) return@mapNotNull null
            RemoteBudget(
                fileId = Json.str(o["fileId"]) ?: return@mapNotNull null,
                groupId = Json.str(o["groupId"]),
                name = Json.str(o["name"]) ?: "Budget",
                encryptKeyId = Json.str(o["encryptKeyId"]),
            )
        }
    }

    fun fileInfo(fileId: String): RemoteFileInfo {
        val o = Json.obj(jsonData(get("/sync/get-user-file-info", mapOf("X-ACTUAL-FILE-ID" to fileId))))
            ?: throw ServerException(404, "file-not-found")
        val metaText = Json.str(o["encryptMeta"])
        val meta =
            when (val m = o["encryptMeta"]) {
                is JsonObject -> m
                else -> metaText?.let { runCatching { Json.parseObject(it) }.getOrNull() }
            }
        return RemoteFileInfo(
            fileId = Json.str(o["fileId"]) ?: fileId,
            groupId = Json.str(o["groupId"]),
            name = Json.str(o["name"]) ?: "Budget",
            encryptKeyId = meta?.let { Json.str(it["keyId"]) },
            encryptIv = meta?.let { Json.str(it["iv"]) },
            encryptAuthTag = meta?.let { Json.str(it["authTag"]) },
        )
    }

    fun getKey(fileId: String): KeyInfo? {
        val body = "{\"fileId\":" + Json.quote(fileId) + "}"
        val o = Json.obj(jsonData(postJson("/sync/user-get-key", body))) ?: return null
        val id = Json.str(o["id"]) ?: return null
        return KeyInfo(id, Json.str(o["salt"]) ?: return null, Json.str(o["test"]))
    }

    /** Downloads the budget file, decrypted when it is encrypted. */
    fun download(info: RemoteFileInfo, key: BudgetKey?): ByteArray {
        val raw = get("/sync/download-user-file", mapOf("X-ACTUAL-FILE-ID" to info.fileId))
        if (info.encryptKeyId == null) return raw
        requireNotNull(key) { "This budget is encrypted" }
        require(key.id == info.encryptKeyId) { "The budget's encryption key has changed" }
        val b64 = Base64.getDecoder()
        return key.decrypt(
            EncryptedData(b64.decode(info.encryptIv), b64.decode(info.encryptAuthTag), raw)
        )
    }

    /** One round of POST /sync. */
    fun sync(body: ByteArray): ByteArray {
        val c = open("/sync/sync", "POST")
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/actual-sync")
        c.setFixedLengthStreamingMode(body.size)
        c.outputStream.use { it.write(body) }
        return readBody(c)
    }
}
