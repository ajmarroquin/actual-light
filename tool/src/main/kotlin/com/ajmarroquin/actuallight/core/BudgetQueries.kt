package com.ajmarroquin.actuallight.core

import java.time.LocalDate

data class Category(
    val id: String,
    val name: String,
    val groupName: String,
    val isIncome: Boolean,
    val hidden: Boolean,
)

data class Account(val id: String, val name: String, val offbudget: Boolean, val closed: Boolean)

data class Payee(val id: String, val name: String, val transferAccount: String?)

data class TransactionRow(
    val id: String,
    val date: Int,
    val amount: Long,
    val payeeName: String?,
    val notes: String?,
    val accountName: String?,
)

/** Read and write the parts of the budget Actual Light shows. Amounts are in cents. */
class BudgetQueries(private val store: BudgetStore) {
    private val db
        get() = store.db

    fun budgetType(): String =
        db.first("SELECT value FROM preferences WHERE id = 'budgetType'")?.get("value").asText()
            ?: "envelope"

    /** Visible categories in budget-sheet order. */
    fun categories(): List<Category> =
        db.query(
                """
                SELECT c.id, c.name, c.is_income, c.hidden, g.name AS gname, g.hidden AS ghidden
                FROM categories c
                LEFT JOIN category_groups g ON g.id = c.cat_group
                WHERE c.tombstone = 0 AND IFNULL(g.tombstone, 0) = 0
                ORDER BY g.is_income, g.sort_order, g.id, c.sort_order, c.id
                """
                    .trimIndent()
            )
            .map {
                Category(
                    id = it["id"].asText()!!,
                    name = it["name"].asText() ?: "",
                    groupName = it["gname"].asText() ?: "",
                    isIncome = it["is_income"].asLong() == 1L,
                    hidden = it["hidden"].asLong() == 1L || it["ghidden"].asLong() == 1L,
                )
            }

    fun accounts(): List<Account> =
        db.query(
                "SELECT id, name, offbudget, closed FROM accounts WHERE tombstone = 0 ORDER BY offbudget, sort_order, id"
            )
            .map {
                Account(
                    it["id"].asText()!!,
                    it["name"].asText() ?: "",
                    it["offbudget"].asLong() == 1L,
                    it["closed"].asLong() == 1L,
                )
            }

    /** Payees people can pick (not transfer payees), most used first. */
    fun payees(): List<Payee> =
        db.query(
                """
                SELECT p.id, p.name, p.transfer_acct, COUNT(t.id) AS n
                FROM payees p
                LEFT JOIN payee_mapping pm ON pm.targetId = p.id
                LEFT JOIN transactions t ON t.description = pm.id AND t.tombstone = 0
                WHERE p.tombstone = 0 AND p.transfer_acct IS NULL AND IFNULL(p.name, '') != ''
                GROUP BY p.id
                ORDER BY n DESC, p.name
                """
                    .trimIndent()
            )
            .map { Payee(it["id"].asText()!!, it["name"].asText()!!, it["transfer_acct"].asText()) }

    /** Payees used most with this category, for the payee screen. */
    fun payeesForCategory(categoryId: String, limit: Int = 6): List<Payee> =
        db.query(
                """
                SELECT p.id, p.name, COUNT(*) AS n, MAX(t.date) AS last
                FROM transactions t
                JOIN payee_mapping pm ON pm.id = t.description
                JOIN payees p ON p.id = pm.targetId
                LEFT JOIN category_mapping cm ON cm.id = t.category
                WHERE t.tombstone = 0 AND cm.transferId = ? AND p.tombstone = 0
                  AND p.transfer_acct IS NULL
                GROUP BY p.id
                ORDER BY n DESC, last DESC
                LIMIT $limit
                """
                    .trimIndent(),
                categoryId,
            )
            .map { Payee(it["id"].asText()!!, it["name"].asText()!!, null) }

    /** This month's transactions in a category, newest first. */
    fun transactions(categoryId: String, month: Int): List<TransactionRow> =
        db.query(
                """
                SELECT t.id, t.date, t.amount, p.name AS payee, t.notes, a.name AS account
                FROM v_transactions_internal_alive t
                LEFT JOIN payees p ON p.id = t.payee
                LEFT JOIN accounts a ON a.id = t.account
                WHERE t.category = ? AND t.date >= ${month * 100} AND t.date <= ${month * 100 + 31}
                  AND t.is_parent = 0
                ORDER BY t.date DESC, t.sort_order DESC
                """
                    .trimIndent(),
                categoryId,
            )
            .map {
                TransactionRow(
                    id = it["id"].asText()!!,
                    date = it["date"].asLong()!!.toInt(),
                    amount = it["amount"].asLong() ?: 0,
                    payeeName = it["payee"].asText(),
                    notes = it["notes"].asText(),
                    accountName = it["account"].asText(),
                )
            }

    /** Budgeted and spent for one category and month, as shown on the budget sheet. */
    fun budgeted(categoryId: String, month: Int): Long =
        db.first(
                "SELECT amount FROM zero_budgets WHERE month = $month AND category = ?",
                categoryId,
            )
            ?.get("amount")
            .asLong() ?: 0

    fun spent(categoryId: String, month: Int): Long = sums()[month to categoryId] ?: 0

    private fun sums(): Map<Pair<Int, String>, Long> {
        val out = HashMap<Pair<Int, String>, Long>()
        db.query(
                """
                SELECT t.category AS category, t.date / 100 AS month, SUM(t.amount) AS amount
                FROM v_transactions_internal_alive t
                LEFT JOIN accounts a ON a.id = t.account
                WHERE t.category IS NOT NULL AND a.offbudget = 0
                GROUP BY t.category, t.date / 100
                """
                    .trimIndent()
            )
            .forEach {
                out[it["month"].asLong()!!.toInt() to it["category"].asText()!!] = it["amount"].asLong() ?: 0
            }
        return out
    }

    /**
     * The Balance column of the envelope budget sheet for [month]: what was budgeted plus what was
     * spent, plus the previous month's balance (only when positive, unless rollover of overspending
     * is turned on for that month). Mirrors loot-core/src/server/budget/envelope.ts.
     */
    fun envelopeBalances(month: Int, today: LocalDate = LocalDate.now()): Map<String, Long> {
        val cats = categories().filter { !it.isIncome }
        val earliest =
            db.first(
                    "SELECT date FROM transactions WHERE isChild = 0 AND date IS NOT NULL ORDER BY date ASC LIMIT 1"
                )
                ?.get("date")
                .asLong()
                ?.toInt()
        val current = Months.of(today)
        val startBase = if (earliest != null) minOf(earliest / 100, current) else current
        val start = Months.minus(startBase, 3)

        val sums = sums()
        val budgets = HashMap<Pair<Int, String>, Pair<Long, Boolean>>()
        db.query(
                """
                SELECT b.month, b.category, b.amount, b.carryover
                FROM zero_budgets b JOIN categories c ON c.id = b.category
                WHERE c.tombstone = 0 AND b.month >= $start AND b.month <= $month
                """
                    .trimIndent()
            )
            .forEach {
                val m = it["month"].asLong()?.toInt() ?: return@forEach
                val cat = it["category"].asText() ?: return@forEach
                budgets[m to cat] = (it["amount"].asLong() ?: 0) to (it["carryover"].asLong() == 1L)
            }

        val out = LinkedHashMap<String, Long>()
        for (cat in cats) {
            var leftover = 0L
            var carry = false
            var m = start
            if (month < start) {
                out[cat.id] = 0
                continue
            }
            while (true) {
                val (budget, carryover) = budgets[m to cat.id] ?: (0L to false)
                val spent = sums[m to cat.id] ?: 0L
                val fromPrev = if (carry) leftover else maxOf(leftover, 0)
                leftover = budget + spent + fromPrev
                carry = carryover
                if (m == month) break
                m = Months.next(m)
            }
            out[cat.id] = leftover
        }
        return out
    }

    // ---------------------------------------------------------------- writes

    /** Adds a payee the way Actual does (a payee plus its mapping) and returns its id. */
    fun addPayee(name: String): String {
        val id = BudgetStore.newId()
        store.change(
            listOf(
                CellMessage("payees", id, "name", Values.serialize(name)),
                CellMessage("payee_mapping", id, "targetId", Values.serialize(id)),
            )
        )
        return id
    }

    /**
     * Adds a plain (not split, not transfer) transaction. [amount] is in cents, negative for
     * spending. Returns the transaction id.
     */
    fun addTransaction(
        accountId: String,
        categoryId: String?,
        amount: Long,
        date: Int,
        payeeId: String?,
        notes: String? = null,
        id: String = BudgetStore.newId(),
    ): String {
        // The same fields, in the same order, that Actual writes for a new transaction.
        val fields = linkedMapOf<String, Any?>(
            "date" to date.toLong(),
            "amount" to amount,
            "category" to categoryId,
            "acct" to accountId,
            "description" to payeeId,
            "cleared" to 1L,
            "sort_order" to System.currentTimeMillis(),
            "reconciled" to 0L,
        )
        if (!notes.isNullOrBlank()) fields["notes"] = notes
        store.change(fields.map { (k, v) -> CellMessage("transactions", id, k, Values.serialize(v)) })
        return id
    }

    /** Deletes a transaction (Actual marks it with a tombstone). */
    fun deleteTransaction(id: String) {
        store.change(listOf(CellMessage("transactions", id, "tombstone", Values.serialize(1L))))
    }
}
