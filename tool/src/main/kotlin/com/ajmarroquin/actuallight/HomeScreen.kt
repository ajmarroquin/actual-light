package com.ajmarroquin.actuallight

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.ajmarroquin.actuallight.core.Months
import com.ajmarroquin.actuallight.core.TransactionRow
import com.thelightphone.sdk.InitialScreen
import com.thelightphone.sdk.LightJob
import com.thelightphone.sdk.LightJobHandler
import com.thelightphone.sdk.LightJobResult
import com.thelightphone.sdk.LightWork
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.gridUnitsAsDp
import java.time.LocalDate
import kotlin.time.Duration.Companion.minutes

/** Syncs in the background every 15 minutes or so, so the balances are fresh when opened. */
@LightJob("sync")
val syncJob: LightJobHandler = { ctx, _ ->
    if (!ActualApp.isSetUp(ctx)) {
        LightJobResult.Success(outputFilePath = null, message = null)
    } else if (ActualApp.sync(ctx) || ActualApp.status.value.syncing) {
        LightJobResult.Success(outputFilePath = null, message = null)
    } else if (ActualApp.status.value.needsSignIn) {
        LightJobResult.Error("Sign in again")
    } else {
        LightJobResult.Retry
    }
}

@InitialScreen
class HomeScreen(sealedActivity: SealedLightActivity) : ActualScreen<Unit>(sealedActivity) {
    private var setUp by mutableStateOf<Boolean?>(null)
    private var lines by mutableStateOf<List<FavoriteLine>>(emptyList())
    private var budgetName by mutableStateOf("")
    private var pending by mutableStateOf(0)
    private var started = false

    override fun willShow() {
        reload()
    }

    private fun reload() =
        work {
            val ok = ActualApp.isSetUp(ctx)
            if (ok) {
                budgetName = ActualApp.budgetName(ctx) ?: "Budget"
                lines = ActualApp.favoriteLines(ctx)
                pending = ActualApp.pendingCount(ctx)
                if (!started) {
                    started = true
                    ActualApp.loadLastSync(ctx)
                    ActualApp.syncInBackground(ctx)
                    LightWork.enqueuePeriodic(ctx, "sync", 15.minutes)
                }
            }
            setUp = ok
        }

    private fun openSetup() {
        navigateTo({ SetupScreen(it) }) { done ->
            if (done == true) {
                reload()
                navigateTo({ FavoritesScreen(it) }) { reload() }
            }
        }
    }

    private fun add(categoryId: String?) {
        navigateTo({ AmountScreen(it, Draft(categoryId = categoryId)) }) { reload() }
    }

    @Composable
    override fun Content() {
        val status by ActualApp.status.collectAsState()
        LaunchedEffect(status.version) { if (setUp == true) reload() }

        when (setUp) {
            null -> Page("Actual Light", back = false) {}
            false ->
                Page(
                    "Actual Light",
                    back = false,
                    bottom = listOf(LightBarButton.Text(text = "SET UP", onClick = ::openSetup)),
                ) {
                    Message(
                        "See your favorite budget categories and add spending to your Actual budget.",
                        Modifier.padding(top = 4f.gridUnitsAsDp()),
                    )
                }
            true -> {
                val sub =
                    when {
                        status.syncing -> "syncing…"
                        status.error != null -> status.error!!
                        pending > 0 -> "$pending change${if (pending == 1) "" else "s"} waiting · " + Fmt.ago(status.lastSyncMillis)
                        else -> Fmt.ago(status.lastSyncMillis)
                    }
                Page(
                    budgetName,
                    subtitle = sub,
                    back = false,
                    right =
                        LightBarButton.LightIcon(
                            icon = LightIcons.SETTINGS,
                            onClick = { navigateTo({ SettingsScreen(it) }) { reload() } },
                        ),
                    bottom = listOf(LightBarButton.Text(text = "ADD", onClick = { add(null) })),
                ) {
                    if (lines.isEmpty()) {
                        Message("No favorites yet.", Modifier.padding(top = 3f.gridUnitsAsDp()))
                        ListRow(
                            "Pick favorites",
                            onClick = { navigateTo({ FavoritesScreen(it) }) { reload() } },
                        )
                    }
                    lines.forEach { line ->
                        ListRow(
                            label = line.category.name,
                            value = Fmt.money(line.balance),
                            onClick = {
                                navigateTo({ CategoryScreen(it, line.category.id, line.category.name) }) { reload() }
                            },
                        )
                    }
                }
            }
        }
    }
}

/** One category: this month's Balance, Budgeted and Spent, and its transactions. */
class CategoryScreen(
    sealedActivity: SealedLightActivity,
    private val categoryId: String,
    private val name: String,
) : ActualScreen<Unit>(sealedActivity) {
    private var balance by mutableStateOf(0L)
    private var budgeted by mutableStateOf(0L)
    private var spent by mutableStateOf(0L)
    private var txns by mutableStateOf<List<TransactionRow>>(emptyList())

    override fun willShow() {
        reload()
    }

    private fun reload() =
        work {
            val q = ActualApp.queries(ctx) ?: return@work
            val month = Months.of(LocalDate.now())
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                balance = q.envelopeBalances(month)[categoryId] ?: 0
                budgeted = q.budgeted(categoryId, month)
                spent = q.spent(categoryId, month)
                txns = q.transactions(categoryId, month)
            }
        }

    @Composable
    override fun Content() {
        val status by ActualApp.status.collectAsState()
        LaunchedEffect(status.version) { reload() }
        Page(
            name,
            bottom =
                listOf(
                    LightBarButton.Text(
                        text = "ADD",
                        onClick = {
                            navigateTo({ AmountScreen(it, Draft(categoryId = categoryId)) }) { reload() }
                        },
                    )
                ),
        ) {
            Box(Modifier.fillMaxWidth()) {
                LightText(text = Fmt.money(balance), variant = LightTextVariant.Title)
            }
            LightText(text = "balance this month", variant = LightTextVariant.Detail, lighten = true)
            ListRow("Budgeted", Fmt.money(budgeted))
            ListRow("Spent", Fmt.money(spent))
            SectionLabel(if (txns.isEmpty()) "No transactions this month" else "This month")
            txns.forEach { t ->
                ListRow(
                    label = t.payeeName ?: t.notes ?: "No payee",
                    value = Fmt.money(t.amount),
                    detail = Fmt.day(Fmt.fromDay(t.date)) + (t.accountName?.let { " · $it" } ?: ""),
                )
            }
        }
    }
}
