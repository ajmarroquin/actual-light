package com.ajmarroquin.actuallight.jvm

import com.ajmarroquin.actuallight.core.ActualServer
import com.ajmarroquin.actuallight.core.BudgetKey
import com.ajmarroquin.actuallight.core.BudgetQueries
import com.ajmarroquin.actuallight.core.BudgetStore
import java.io.File
import java.nio.file.Files
import java.time.LocalDate
import kotlin.system.exitProcess

/**
 * Prints the budget sheet's Balance column the way Actual Light computes it, so you can compare
 * it with Actual on the web. It only downloads and reads your budget; it changes nothing.
 *
 *   java -jar check-balances.jar --server https://actual.example.com [--budget "My Budget"] [--month 2026-12]
 *
 * Secrets are read from ACTUAL_API_KEY or ACTUAL_PASSWORD, and ACTUAL_ENCRYPTION_PASSWORD, or
 * asked for at the prompt (typing is hidden). They are never written to disk.
 */
fun main(args: Array<String>) {
    val opts = parseArgs(args)
    val url = opts["server"] ?: usage()
    val server = ActualServer(url)

    val apiKey = System.getenv("ACTUAL_API_KEY")?.takeIf { it.isNotBlank() }
    if (apiKey != null) {
        server.token = apiKey
    } else {
        val password = System.getenv("ACTUAL_PASSWORD")?.takeIf { it.isNotEmpty() }
            ?: secret("Server password (or set ACTUAL_API_KEY): ")
        server.login(password)
    }

    val budgets = server.listBudgets()
    if (budgets.isEmpty()) fail("No budgets on this server for this sign-in.")
    val wanted = opts["budget"]
    val budget =
        when {
            wanted != null -> budgets.firstOrNull { it.name.equals(wanted, ignoreCase = true) }
                ?: fail("No budget named \"$wanted\". Budgets: " + budgets.joinToString { it.name })
            budgets.size == 1 -> budgets.single()
            else -> fail("Pick one with --budget. Budgets: " + budgets.joinToString { it.name })
        }

    var key: BudgetKey? = null
    if (budget.encryptKeyId != null) {
        val info = server.getKey(budget.fileId) ?: fail("The server has no key for this budget.")
        val pw = System.getenv("ACTUAL_ENCRYPTION_PASSWORD")?.takeIf { it.isNotEmpty() }
            ?: secret("Encryption password for ${budget.name}: ")
        key = BudgetKey.derive(pw, info.id, info.salt, info.test ?: fail("The server has no key test."))
    }

    val dir = opts["data"]?.let { File(it) } ?: Files.createTempDirectory("actual-light-check").toFile()
    val store = BudgetStore.download(server, budget.fileId, key, dir) { JdbcDb(it) }
    store.use {
        val q = BudgetQueries(it)
        val month =
            opts["month"]?.let { m -> m.replace("-", "").toInt() }
                ?: LocalDate.now().let { d -> d.year * 100 + d.monthValue }
        println("Budget: ${budget.name}  (${q.budgetType()} budget)")
        println("Month:  ${month / 100}-${(month % 100).toString().padStart(2, '0')}")
        if (q.budgetType() != "envelope") {
            println("This budget uses tracking budgeting, which Actual Light doesn't show yet.")
            return
        }
        val balances = q.envelopeBalances(month)
        var group = ""
        for (c in q.categories()) {
            if (c.isIncome) continue
            if (c.groupName != group) {
                group = c.groupName
                println()
                println(group)
            }
            val bal = balances[c.id] ?: 0
            val name = (c.name + if (c.hidden) " (hidden)" else "").take(34)
            println("  " + name.padEnd(36) + money(bal).padStart(14))
        }
    }
    if (opts["data"] == null) dir.deleteRecursively()
}

fun money(cents: Long): String {
    val sign = if (cents < 0) "-" else ""
    val abs = Math.abs(cents)
    val dollars = (abs / 100).toString().reversed().chunked(3).joinToString(",").reversed()
    return sign + dollars + "." + (abs % 100).toString().padStart(2, '0')
}

private fun secret(prompt: String): String {
    val console = System.console() ?: fail("No terminal to ask for a password; use the environment variables instead.")
    return String(console.readPassword(prompt) ?: fail("No password given."))
}

private fun parseArgs(args: Array<String>): Map<String, String> {
    val out = HashMap<String, String>()
    var i = 0
    while (i < args.size) {
        val a = args[i]
        if (!a.startsWith("--") || i + 1 >= args.size) usage()
        out[a.removePrefix("--")] = args[i + 1]
        i += 2
    }
    return out
}

private fun usage(): Nothing =
    fail("Usage: check-balances --server URL [--budget NAME] [--month YYYY-MM] [--data DIR]")

private fun fail(msg: String): Nothing {
    System.err.println(msg)
    exitProcess(1)
}
