package com.ajmarroquin.actuallight.core

import java.io.ByteArrayInputStream
import java.io.File
import java.util.UUID
import java.util.zip.ZipInputStream

/** The server's copy of the budget was reset or re-keyed, so it has to be downloaded again. */
class BudgetResetException(reason: String) : Exception("The budget needs a fresh download ($reason)")

class OutOfSyncException : Exception("Couldn't get in step with the server")

/** A message with its timestamp: one change to one cell. */
data class Stamped(val timestamp: Timestamp, val msg: CellMessage)

/**
 * One budget on this device: a local SQLite copy of the budget plus its sync state. It applies
 * changes the way Actual does (loot-core/src/server/sync/index.ts), so the copy stays identical to
 * what Actual itself would have, and every local change is logged in messages_crdt until the
 * server has it.
 */
class BudgetStore
private constructor(
    val dir: File,
    val db: SqlDb,
    meta: BudgetMeta,
) : AutoCloseable {

    var meta: BudgetMeta = meta
        private set

    var clock: Clock = loadClock()
        private set

    private val lock = Any()

    private fun loadClock(): Clock {
        val row = db.first("SELECT clock FROM messages_clock WHERE id = 1")
        val existing = row?.get("clock").asText()
        if (existing != null) return Clock.deserialize(existing)
        val c = Clock(0, 0, Timestamp.makeClientId(), Merkle.empty())
        db.exec("INSERT OR REPLACE INTO messages_clock (id, clock) VALUES (1, ?)", c.serialize())
        return c
    }

    private fun saveMeta(m: BudgetMeta) {
        meta = m
        m.save(File(dir, META_FILE))
    }

    override fun close() = db.close()

    // ---------------------------------------------------------------- applying messages

    /**
     * Applies messages in one transaction, like Actual's applyMessages: skips ones already logged,
     * marks ones that a later logged change overrides as old (logged, not applied), writes the
     * rest to the tables, logs everything in messages_crdt and updates the merkle trie.
     */
    fun applyMessages(input: List<Stamped>, received: Boolean) {
        if (input.isEmpty()) return
        synchronized(lock) {
            val savedMillis = clock.millis
            val savedCounter = clock.counter
            var merkle = clock.merkle.copy()
            try {
                db.transaction {
                    if (received) {
                        val latest =
                            input.maxWith(compareBy<Stamped> { it.timestamp.millis }.thenBy { it.timestamp.counter })
                        clock.recv(latest.timestamp)
                    }
                    val compared = compare(input.distinctBy { it.timestamp.toString() })
                    val sorted = compared.sortedBy { it.first.timestamp.toString() }
                    for ((s, old) in sorted) {
                        if (!old) apply(s.msg)
                        db.exec(
                            "INSERT INTO messages_crdt (timestamp, dataset, row, column, value) VALUES (?, ?, ?, ?, ?)",
                            s.timestamp.toString(),
                            s.msg.dataset,
                            s.msg.row,
                            s.msg.column,
                            s.msg.value,
                        )
                        merkle.insert(s.timestamp)
                    }
                    merkle = merkle.prune()
                    val newClock = Clock(clock.millis, clock.counter, clock.node, merkle)
                    db.exec(
                        "INSERT OR REPLACE INTO messages_clock (id, clock) VALUES (1, ?)",
                        newClock.serialize(),
                    )
                }
            } catch (e: Exception) {
                clock.millis = savedMillis
                clock.counter = savedCounter
                throw e
            }
            clock.merkle = merkle
        }
    }

    /** Returns each new message with whether it is "old". Already-logged messages are dropped. */
    private fun compare(messages: List<Stamped>): List<Pair<Stamped, Boolean>> {
        val oldest = HashMap<Triple<String, String, String>, String>()
        for (s in messages) {
            val k = Triple(s.msg.dataset, s.msg.row, s.msg.column)
            val ts = s.timestamp.toString()
            val cur = oldest[k]
            if (cur == null || ts < cur) oldest[k] = ts
        }
        val logged = HashMap<Triple<String, String, String>, MutableList<String>>()
        for ((k, ts) in oldest) {
            val rows =
                db.query(
                    "SELECT timestamp FROM messages_crdt WHERE dataset = ? AND row = ? AND column = ? AND timestamp >= ?",
                    k.first,
                    k.second,
                    k.third,
                    ts,
                )
            if (rows.isNotEmpty()) logged[k] = rows.mapNotNull { it["timestamp"].asText() }.toMutableList()
        }
        val out = ArrayList<Pair<Stamped, Boolean>>(messages.size)
        for (s in messages) {
            val ts = s.timestamp.toString()
            val l = logged[Triple(s.msg.dataset, s.msg.row, s.msg.column)]
            when {
                l == null -> out += s to false
                ts in l -> {}
                l.any { it > ts } -> out += s to true
                else -> out += s to false
            }
        }
        return out
    }

    private fun quoteId(id: String) = "\"" + id.replace("\"", "\"\"") + "\""

    /** Writes one message to its table. Unknown tables, columns or value formats are skipped. */
    private fun apply(m: CellMessage) {
        if (m.dataset == "prefs" || m.dataset == "spreadsheet_cells") return
        val value = Values.deserialize(m.value)
        if (value is UnknownValue) return
        val table = quoteId(m.dataset)
        try {
            val exists = db.query("SELECT 1 AS x FROM $table WHERE id = ?", m.row).isNotEmpty()
            if (exists) {
                db.exec("UPDATE $table SET ${quoteId(m.column)} = ? WHERE id = ?", value, m.row)
            } else {
                db.exec("INSERT INTO $table (id, ${quoteId(m.column)}) VALUES (?, ?)", m.row, value)
            }
        } catch (e: Exception) {
            if (!isMissingSchemaError(e)) throw e
        }
    }

    /** Records local changes: stamps them with the clock, applies them and logs them for sync. */
    fun change(messages: List<CellMessage>) {
        if (messages.isEmpty()) return
        synchronized(lock) {
            val stamped = messages.map { Stamped(clock.send(), it) }
            applyMessages(stamped, received = false)
        }
    }

    fun messagesSince(since: String): List<Stamped> =
        db.query(
                "SELECT timestamp, dataset, row, column, value FROM messages_crdt WHERE timestamp > ? ORDER BY timestamp",
                since,
            )
            .mapNotNull { r ->
                val ts = Timestamp.parse(r["timestamp"].asText() ?: return@mapNotNull null) ?: return@mapNotNull null
                Stamped(
                    ts,
                    CellMessage(
                        r["dataset"].asText()!!,
                        r["row"].asText()!!,
                        r["column"].asText()!!,
                        r["value"].asText() ?: "0:",
                    ),
                )
            }

    /** How many local changes the server hasn't confirmed yet. */
    fun pendingChanges(): Int {
        val since = meta.lastSyncedTimestamp ?: return 0
        val node = clock.node
        return messagesSince(since).count { it.timestamp.node == node }
    }

    // ---------------------------------------------------------------- sync

    /**
     * Sends local changes and receives everyone else's until this copy's merkle trie matches the
     * server's (Actual's _fullSync). Safe to retry: the server ignores messages it already has.
     * Run one at a time. Local changes can still be made while it waits for the server; they go
     * out in another round before it finishes.
     */
    fun sync(server: ActualServer, key: BudgetKey?) = fullSync(server, key, null, 0, null)

    private fun fullSync(server: ActualServer, key: BudgetKey?, sinceArg: String?, count: Int, prevDiff: Long?) {
        val since =
            sinceArg
                ?: meta.lastSyncedTimestamp
                ?: Timestamp.since(System.currentTimeMillis() - 5 * 60 * 1000)
        val (currentTime, local) = synchronized(lock) { clock.timestamp.toString() to messagesSince(since) }

        val serverMessages = LinkedHashMap<String, Envelope>()
        var serverMerkle = ""
        val batches = if (local.isEmpty()) listOf(emptyList()) else local.chunked(BATCH_SIZE)
        for ((i, batch) in batches.withIndex()) {
            val body =
                Proto.encodeSyncRequest(
                    batch.map { encode(it, key) },
                    fileId = meta.cloudFileId,
                    groupId = meta.groupId,
                    keyId = meta.encryptKeyId ?: "",
                    since = if (i == 0) since else currentTime,
                )
            val res =
                try {
                    server.sync(body)
                } catch (e: ServerException) {
                    if (e.status == 400 && e.reason in RESET_REASONS) throw BudgetResetException(e.reason)
                    throw e
                }
            val (envelopes, merkleJson) = Proto.decodeSyncResponse(res)
            for (env in envelopes) serverMessages[env.timestamp] = env
            serverMerkle = merkleJson
        }

        val received =
            serverMessages.values.mapNotNull { env ->
                val ts = Timestamp.parse(env.timestamp) ?: return@mapNotNull null
                Stamped(ts, decode(env, key))
            }
        applyMessages(received, received = true)

        val remote = Merkle.fromJson(Json.parse(serverMerkle))
        val diff =
            synchronized(lock) {
                // Together, so a change made meanwhile can't be marked as sent.
                Merkle.diff(remote, clock.merkle).also {
                    val now = clock.timestamp.toString()
                    if (it == null && now != meta.lastSyncedTimestamp) saveMeta(meta.copy(lastSyncedTimestamp = now))
                }
            }
        if (diff != null) {
            if ((count >= 10 && diff == prevDiff) || count >= 100) throw OutOfSyncException()
            fullSync(server, key, Timestamp.since(diff), count + 1, diff)
        }
    }

    private fun encode(s: Stamped, key: BudgetKey?): Envelope {
        val plain = Proto.encodeMessage(s.msg)
        if (meta.encryptKeyId == null) return Envelope(s.timestamp.toString(), false, plain)
        requireNotNull(key) { "missing-key" }
        return Envelope(s.timestamp.toString(), true, Proto.encodeEncryptedData(key.encrypt(plain)))
    }

    private fun decode(env: Envelope, key: BudgetKey?): CellMessage {
        if (!env.isEncrypted) return Proto.decodeMessage(env.content)
        requireNotNull(key) { "missing-key" }
        return Proto.decodeMessage(key.decrypt(Proto.decodeEncryptedData(env.content)))
    }

    companion object {
        const val DB_FILE = "db.sqlite"
        const val META_FILE = "meta.json"
        private const val BATCH_SIZE = 2000
        private val RESET_REASONS = setOf("file-has-reset", "file-has-new-key", "file-not-found", "file-needs-upload")

        fun exists(dir: File) = File(dir, DB_FILE).exists() && File(dir, META_FILE).exists()

        fun open(dir: File, openDb: (File) -> SqlDb): BudgetStore {
            val meta = BudgetMeta.load(File(dir, META_FILE)) ?: error("No budget downloaded")
            return BudgetStore(dir, openDb(File(dir, DB_FILE)), meta)
        }

        /**
         * Downloads the budget, replaces anything in [dir] with it, gives this device its own clock
         * node (Actual's resetClock) and syncs it up to date.
         */
        fun download(
            server: ActualServer,
            fileId: String,
            key: BudgetKey?,
            dir: File,
            openDb: (File) -> SqlDb,
        ): BudgetStore {
            val info = server.fileInfo(fileId)
            val zip = server.download(info, key)
            val (dbBytes, metaBytes) = unzip(zip)
            val uploaded = metaBytes?.let { runCatching { Json.parseObject(it.toString(Charsets.UTF_8)) }.getOrNull() }

            dir.mkdirs()
            val tmp = File(dir, "$DB_FILE.download")
            tmp.writeBytes(dbBytes)
            listOf(DB_FILE, "$DB_FILE-journal", "$DB_FILE-wal", "$DB_FILE-shm").forEach { File(dir, it).delete() }
            check(tmp.renameTo(File(dir, DB_FILE))) { "Couldn't save the budget" }

            val meta =
                BudgetMeta(
                    cloudFileId = info.fileId,
                    groupId = info.groupId ?: error("The server didn't say which sync group the budget is in"),
                    encryptKeyId = info.encryptKeyId,
                    budgetName = uploaded?.let { Json.str(it["budgetName"]) } ?: info.name,
                    lastSyncedTimestamp = uploaded?.let { Json.str(it["lastSyncedTimestamp"]) },
                )
            meta.save(File(dir, META_FILE))

            val store = BudgetStore(dir, openDb(File(dir, DB_FILE)), meta)
            runCatching { store.db.exec("DELETE FROM kvcache") }
            runCatching { store.db.exec("DELETE FROM kvcache_key") }
            // A downloaded file always needs a fresh node id so this device's changes are its own.
            store.clock.node = Timestamp.makeClientId()
            store.db.exec("INSERT OR REPLACE INTO messages_clock (id, clock) VALUES (1, ?)", store.clock.serialize())
            store.sync(server, key)
            return store
        }

        private fun unzip(zip: ByteArray): Pair<ByteArray, ByteArray?> {
            val entries = HashMap<String, ByteArray>()
            ZipInputStream(ByteArrayInputStream(zip)).use { z ->
                var total = 0L
                while (true) {
                    val e = z.nextEntry ?: break
                    if (e.isDirectory) continue
                    val name = e.name
                    if (name == "db.sqlite" || name.endsWith("/db.sqlite") ||
                        name == "metadata.json" || name.endsWith("/metadata.json")
                    ) {
                        val bytes = z.readBytes()
                        total += bytes.size
                        require(total < 2L * 1024 * 1024 * 1024) { "Budget file is too large" }
                        entries[name] = bytes
                    }
                }
            }
            val dbName =
                entries.keys.filter { it.endsWith("db.sqlite") }.minByOrNull { it.length }
                    ?: error("The download isn't an Actual budget")
            val prefix = dbName.removeSuffix("db.sqlite")
            return entries.getValue(dbName) to entries[prefix + "metadata.json"]
        }

        fun newId(): String = UUID.randomUUID().toString()
    }
}
