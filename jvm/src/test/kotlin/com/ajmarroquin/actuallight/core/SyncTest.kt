package com.ajmarroquin.actuallight.core

import com.ajmarroquin.actuallight.jvm.JdbcDb
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.time.LocalDate
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject

/**
 * Checks the sync code against a real Actual server holding the "Light Test" budget made by
 * testing/seed.mjs, and the balances Actual itself computed for it (expected.json).
 *
 * Set ACTUAL_TEST_SERVER (e.g. http://127.0.0.1:5006) and ACTUAL_TEST_EXPECTED to run it.
 */
class SyncTest {
    private val url = System.getenv("ACTUAL_TEST_SERVER").orEmpty()
    private val expectedFile = System.getenv("ACTUAL_TEST_EXPECTED").orEmpty()
    private val enabled = url.isNotEmpty() && expectedFile.isNotEmpty()

    private fun download(dir: File): Pair<BudgetStore, Pair<ActualServer, BudgetKey?>> {
        val server = ActualServer(url)
        server.login(System.getenv("ACTUAL_TEST_PASSWORD") ?: "testpass")
        val budget = server.listBudgets().first { it.name == "Light Test" }
        val k = server.getKey(budget.fileId)!!
        val key = BudgetKey.derive(
            System.getenv("ACTUAL_TEST_KEY_PASSWORD") ?: "correct horse battery", k.id, k.salt, k.test!!,
        )
        return BudgetStore.download(server, budget.fileId, key, dir) { JdbcDb(it) } to (server to key)
    }

    @Test
    fun balancesMatchActual() {
        if (!enabled) {
            println("skipped: ACTUAL_TEST_SERVER not set")
            return
        }
        val expected = Json.parseObject(File(expectedFile).readText())
        val dir = Files.createTempDirectory("al-test").toFile()
        val (store, _) = download(dir)
        store.use {
            val q = BudgetQueries(it)
            assertEquals("envelope", q.budgetType())
            val months = expected["months"] as JsonObject
            var checked = 0
            for ((monthName, cats) in months) {
                val month = monthName.replace("-", "").toInt()
                val balances = q.envelopeBalances(month, LocalDate.of(2026, 12, 14))
                for ((name, v) in cats as JsonObject) {
                    val o = v as JsonObject
                    val id = Json.str(o["id"])!!
                    assertEquals(Json.long(o["balance"]), balances[id], "$monthName $name balance")
                    assertEquals(Json.long(o["budgeted"]), q.budgeted(id, month), "$monthName $name budgeted")
                    assertEquals(Json.long(o["spent"]), q.spent(id, month), "$monthName $name spent")
                    checked++
                }
            }
            println("checked $checked balances against Actual")
        }
        dir.deleteRecursively()
    }

    /**
     * Adds a payee and a transaction on one "phone", syncs, checks a second fresh copy sees the
     * same balance, re-sends the same changes to make sure nothing doubles, then deletes it.
     * Set ACTUAL_TEST_KEEP=1 to leave the transaction in place for checking in Actual itself.
     */
    @Test
    fun addTransactionRoundTrip() {
        if (!enabled) return
        val expected = Json.parseObject(File(expectedFile).readText())
        val ids = expected["ids"] as JsonObject
        val groceries = Json.str(ids["groceries"])!!
        val checking = Json.str(ids["checking"])!!
        val today = LocalDate.of(2026, 12, 14)
        val dirA = Files.createTempDirectory("al-a").toFile()
        val dirB = Files.createTempDirectory("al-b").toFile()
        val (a, conn) = download(dirA)
        val (server, key) = conn
        val qa = BudgetQueries(a)
        val before = qa.envelopeBalances(202612, today)[groceries]!!

        // Offline first: the change shows locally before any sync.
        val payee = qa.addPayee("Light Phone Test Shop")
        val txn = qa.addTransaction(checking, groceries, -1234, 20261214, payee)
        assertEquals(before - 1234, qa.envelopeBalances(202612, today)[groceries])
        assertEquals(10, a.pendingChanges())
        a.sync(server, key)
        assertEquals(0, a.pendingChanges())

        val (b, _) = download(dirB)
        val qb = BudgetQueries(b)
        assertEquals(before - 1234, qb.envelopeBalances(202612, today)[groceries])
        val row = qb.transactions(groceries, 202612).single { it.id == txn }
        assertEquals("Light Phone Test Shop", row.payeeName)
        assertEquals(-1234, row.amount)

        // A retry that re-sends everything must not double anything.
        val sent = a.messagesSince(Timestamp.since(0)).filter { it.timestamp.node == a.clock.node }
        assertEquals(10, sent.size)
        val serverBody = Proto.encodeSyncRequest(
            sent.map { Envelope(it.timestamp.toString(), true, Proto.encodeEncryptedData(key!!.encrypt(Proto.encodeMessage(it.msg)))) },
            a.meta.cloudFileId, a.meta.groupId, a.meta.encryptKeyId!!, Timestamp.since(System.currentTimeMillis()),
        )
        server.sync(serverBody)
        b.sync(server, key)
        assertEquals(before - 1234, qb.envelopeBalances(202612, today)[groceries])
        assertEquals(1, qb.transactions(groceries, 202612).count { it.id == txn })

        if (System.getenv("ACTUAL_TEST_KEEP") != "1") {
            qb.deleteTransaction(txn)
            b.sync(server, key)
            a.sync(server, key)
            assertEquals(before, qa.envelopeBalances(202612, today)[groceries])
        }
        println("txn $txn payee $payee")
        a.close(); b.close()
        dirA.deleteRecursively(); dirB.deleteRecursively()
    }

    /** A change made while a sync waits for the server must go out in that sync, not get lost. */
    @Test
    fun changeDuringSyncIsSent() {
        if (!enabled) return
        val ids = Json.parseObject(File(expectedFile).readText())["ids"] as JsonObject
        val groceries = Json.str(ids["groceries"])!!
        val checking = Json.str(ids["checking"])!!
        val dirA = Files.createTempDirectory("al-a").toFile()
        val dirB = Files.createTempDirectory("al-b").toFile()
        val (a, conn) = download(dirA)
        val (server, key) = conn
        val qa = BudgetQueries(a)

        // Passes requests on to the real server, adding a transaction before the first answer.
        var txn: String? = null
        var savedWhileWaiting = false
        val slow = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        slow.createContext("/sync/sync") { x ->
            val answer = server.sync(x.requestBody.readBytes())
            if (txn == null) {
                val save = thread { txn = qa.addTransaction(checking, groceries, -777, 20261215, null) }
                save.join(5_000)
                savedWhileWaiting = !save.isAlive
            }
            x.sendResponseHeaders(200, answer.size.toLong())
            x.responseBody.use { it.write(answer) }
        }
        slow.start()
        try {
            a.sync(ActualServer("http://127.0.0.1:${slow.address.port}", server.token), key)
        } finally {
            slow.stop(0)
        }
        assertTrue(savedWhileWaiting, "saving waited for the server")
        assertEquals(0, a.pendingChanges())

        val (b, _) = download(dirB)
        val qb = BudgetQueries(b)
        assertEquals(1, qb.transactions(groceries, 202612).count { it.id == txn })
        qb.deleteTransaction(txn!!)
        b.sync(server, key)
        a.close(); b.close()
        dirA.deleteRecursively(); dirB.deleteRecursively()
    }
}
