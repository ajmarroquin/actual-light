package com.ajmarroquin.actuallight

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import com.ajmarroquin.actuallight.core.Account
import com.ajmarroquin.actuallight.core.Category
import com.ajmarroquin.actuallight.core.Payee
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.textentry.LightTextEditResult
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightIcon
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.lightClickable
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Step 1 of adding: the amount, typed like a cash register (1, 2, 3, 4 gives 12.34). Spending is
 * the default; the +/- key switches to money coming in. Returns true once the transaction is saved.
 */
class AmountScreen(sealedActivity: SealedLightActivity, private val start: Draft) :
    ActualScreen<Boolean>(sealedActivity) {
    private var cents by mutableStateOf(kotlin.math.abs(start.amount))
    private var expense by mutableStateOf(start.amount <= 0)

    private fun press(key: String) {
        when (key) {
            "<" -> cents /= 10
            "±" -> expense = !expense
            else -> if (cents < 100_000_000_00L) cents = cents * 10 + key.toLong()
        }
    }

    private fun next() {
        if (cents == 0L) return
        val d = start.copy(amount = if (expense) -cents else cents)
        if (d.categoryId == null) {
            navigateTo({ CategoryPickerScreen(it) }) { cat -> if (cat != null) toPayee(d.copy(categoryId = cat)) }
        } else {
            toPayee(d)
        }
    }

    private fun toPayee(d: Draft) {
        navigateTo({ PayeeScreen(it, d) }) { saved -> if (saved == true) goBack(true) }
    }

    @Composable
    override fun Content() {
        Page(
            if (expense) "Spent" else "Received",
            scroll = false,
            bottom = listOf(LightBarButton.Text(text = "NEXT", enabled = cents > 0, onClick = ::next)),
        ) {
            LightText(
                text = Fmt.money(if (expense) -cents else cents, plus = true),
                variant = LightTextVariant.Title,
                align = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(vertical = 1f.gridUnitsAsDp()),
            )
            val keys = listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf("±", "0", "<"))
            Column(Modifier.fillMaxWidth().weight(1f)) {
                keys.forEach { row ->
                    Row(Modifier.fillMaxWidth().weight(1f)) {
                        row.forEach { k ->
                            Box(
                                Modifier.weight(1f).height(3.5f.gridUnitsAsDp()).lightClickable { press(k) },
                                contentAlignment = Alignment.Center,
                            ) {
                                if (k == "<") {
                                    LightIcon(icon = LightIcons.BACK)
                                } else {
                                    LightText(
                                        // The sign key shows what tapping it switches to.
                                        text = if (k == "±") (if (expense) "+" else "-") else k,
                                        variant = LightTextVariant.Heading,
                                        align = TextAlign.Center,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Picks a category: favorites first, then every visible category by group. */
class CategoryPickerScreen(sealedActivity: SealedLightActivity) : ActualScreen<String>(sealedActivity) {
    private var favorites by mutableStateOf<List<Category>>(emptyList())
    private var groups by mutableStateOf<List<Pair<String, List<Category>>>>(emptyList())

    override fun willShow() {
        super.willShow()
        work {
            val q = ActualApp.queries(ctx) ?: return@work
            val favIds = ActualApp.favoriteIds(ctx)
            val all = withContext(Dispatchers.IO) { q.categories() }.filter { !it.hidden }
            val byId = all.associateBy { it.id }
            favorites = favIds.mapNotNull { byId[it] }
            groups =
                all.sortedBy { it.isIncome }
                    .groupBy { it.groupName }
                    .map { it.key to it.value }
        }
    }

    @Composable
    override fun Content() {
        Page("Category") {
            if (favorites.isNotEmpty()) {
                SectionLabel("Favorites")
                favorites.forEach { c -> ListRow(c.name, onClick = { goBack(c.id) }) }
            }
            groups.forEach { (group, cats) ->
                SectionLabel(group)
                cats.forEach { c -> ListRow(c.name, onClick = { goBack(c.id) }) }
            }
        }
    }
}

/** Step 2: who it was paid to. Shows the payees used most with this category first. */
class PayeeScreen(sealedActivity: SealedLightActivity, private val draft: Draft) :
    ActualScreen<Boolean>(sealedActivity) {
    private var frequent by mutableStateOf<List<Payee>>(emptyList())
    private var others by mutableStateOf<List<Payee>>(emptyList())
    private var loaded = false

    override fun willShow() {
        super.willShow()
        if (loaded) return
        work {
            val q = ActualApp.queries(ctx) ?: return@work
            withContext(Dispatchers.IO) {
                val f = draft.categoryId?.let { q.payeesForCategory(it) } ?: emptyList()
                frequent = f
                val ids = f.map { it.id }.toSet()
                others = q.payees().filter { it.id !in ids }
            }
            loaded = true
        }
    }

    private fun review(d: Draft) {
        navigateTo({ ReviewScreen(it, d) }) { saved ->
            // true: saved, so close the whole add flow. false: they tapped the amount to change it.
            if (saved != null) goBack(saved)
        }
    }

    private fun newPayee() {
        editText(title = "New payee", text = "", singleLine = true, submitLabel = "NEXT") { r ->
            if (r is LightTextEditResult.Submitted && r.text.isNotBlank()) {
                review(draft.copy(payeeId = null, newPayeeName = r.text.trim()))
            }
        }
    }

    @Composable
    override fun Content() {
        Page(
            "Payee",
            bottom =
                listOf(
                    LightBarButton.Text(text = "NEW", onClick = ::newPayee),
                    LightBarButton.Text(text = "SKIP", onClick = { review(draft.copy(payeeId = null, newPayeeName = null)) }),
                ),
        ) {
            if (frequent.isNotEmpty()) SectionLabel("Used most here")
            frequent.forEach { p -> ListRow(p.name, onClick = { review(draft.copy(payeeId = p.id, newPayeeName = null)) }) }
            if (others.isNotEmpty()) SectionLabel("All payees")
            others.forEach { p -> ListRow(p.name, onClick = { review(draft.copy(payeeId = p.id, newPayeeName = null)) }) }
        }
    }
}

/** Step 3: check everything, change any line, then save. After saving it shows the new balance. */
class ReviewScreen(sealedActivity: SealedLightActivity, start: Draft) : ActualScreen<Boolean>(sealedActivity) {
    private var draft by mutableStateOf(start)
    private var accounts by mutableStateOf<List<Account>>(emptyList())
    private var categories by mutableStateOf<Map<String, Category>>(emptyMap())
    private var payeeName by mutableStateOf<String?>(start.newPayeeName)
    private var savedBalance by mutableStateOf<Long?>(null)
    private var saving = false
    private var loaded = false

    override fun willShow() {
        super.willShow()
        if (loaded) return
        work {
            val q = ActualApp.queries(ctx) ?: return@work
            withContext(Dispatchers.IO) {
                accounts = q.accounts()
                categories = q.categories().associateBy { it.id }
                draft.payeeId?.let { id -> payeeName = q.payees().firstOrNull { it.id == id }?.name }
            }
            if (draft.accountId == null) {
                draft = draft.copy(accountId = ActualApp.defaultAccount(ctx, accounts)?.id)
            }
            loaded = true
        }
    }

    private fun save() {
        if (saving || savedBalance != null) return
        if (draft.accountId == null) {
            errorMessage = "Pick an account first."
            return
        }
        saving = true
        work("Saving…") {
            try {
                savedBalance = ActualApp.save(ctx, draft)
            } finally {
                saving = false
            }
        }
    }

    @Composable
    override fun Content() {
        val catName = draft.categoryId?.let { categories[it]?.name } ?: "No category"
        val saved = savedBalance
        if (saved != null) {
            Page(
                "Saved",
                back = false,
                bottom = listOf(LightBarButton.Text(text = "DONE", onClick = { goBack(true) })),
            ) {
                Message(Fmt.money(draft.amount) + " · " + catName, Modifier.padding(top = 3f.gridUnitsAsDp()))
                LightText(
                    text = Fmt.money(saved),
                    variant = LightTextVariant.Title,
                    align = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(top = 2f.gridUnitsAsDp()),
                )
                Message("$catName balance")
            }
            return
        }
        val account = accounts.firstOrNull { it.id == draft.accountId }
        Page("Review", bottom = listOf(LightBarButton.Text(text = "SAVE", onClick = ::save))) {
            ListRow("Amount", Fmt.money(draft.amount, plus = true), onClick = { goBack(false) })
            ListRow(
                "Category",
                catName,
                onClick = {
                    navigateTo({ CategoryPickerScreen(it) }) { c -> if (c != null) draft = draft.copy(categoryId = c) }
                },
            )
            ListRow("Payee", payeeName ?: "None", onClick = { goBack() })
            ListRow(
                "Account",
                account?.name ?: "Pick one",
                onClick = {
                    navigateTo({ AccountPickerScreen(it) }) { a -> if (a != null) draft = draft.copy(accountId = a) }
                },
            )
            ListRow(
                "Date",
                Fmt.day(draft.date),
                onClick = {
                    navigateTo({ DatePickerScreen(it) }) { d ->
                        if (d != null) draft = draft.copy(date = LocalDate.ofEpochDay(d))
                    }
                },
            )
            if (account?.offbudget == true) {
                Message("This is an off-budget account, so category balances won't change.", Modifier.padding(top = 1f.gridUnitsAsDp()))
            }
        }
    }
}

class AccountPickerScreen(sealedActivity: SealedLightActivity) : ActualScreen<String>(sealedActivity) {
    private var accounts by mutableStateOf<List<Account>>(emptyList())

    override fun willShow() {
        super.willShow()
        work {
            val q = ActualApp.queries(ctx) ?: return@work
            accounts = withContext(Dispatchers.IO) { q.accounts() }.filter { !it.closed }.sortedBy { it.offbudget }
        }
    }

    @Composable
    override fun Content() {
        Page("Account") {
            accounts.forEach { a ->
                ListRow(a.name, if (a.offbudget) "off budget" else null, onClick = { goBack(a.id) })
            }
        }
    }
}

/** The last month of days, newest first. Returns the picked day as an epoch day. */
class DatePickerScreen(sealedActivity: SealedLightActivity) : ActualScreen<Long>(sealedActivity) {
    @Composable
    override fun Content() {
        val today = LocalDate.now()
        Page("Date") {
            (0L until 31L).forEach { i ->
                val d = today.minusDays(i)
                ListRow(Fmt.day(d, today), onClick = { goBack(d.toEpochDay()) })
            }
        }
    }
}
