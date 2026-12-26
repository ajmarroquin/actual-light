package com.ajmarroquin.actuallight

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.ajmarroquin.actuallight.core.ActualServer
import com.ajmarroquin.actuallight.core.Category
import com.ajmarroquin.actuallight.core.RemoteBudget
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.textentry.LightTextEditResult
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.gridUnitsAsDp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Server address and sign-in. Returns true once a budget is downloaded. */
class SetupScreen(sealedActivity: SealedLightActivity) : ActualScreen<Boolean>(sealedActivity) {
    private var url by mutableStateOf("")
    private var loaded = false

    override fun willShow() {
        super.willShow()
        if (loaded) return
        loaded = true
        work { ActualApp.serverUrl(ctx)?.let { url = it } }
    }

    private fun editUrl() {
        editText(
            title = "Server address",
            text = url,
            singleLine = true,
            autoCapitalize = false,
            submitLabel = "NEXT",
        ) { r ->
            if (r is LightTextEditResult.Submitted && r.text.isNotBlank()) {
                url = ActualApp.normalizeUrl(r.text)
                signIn()
            }
        }
    }

    private fun signIn() {
        if (url.isBlank()) return editUrl()
        editText(
            title = "API key or server password",
            text = "",
            singleLine = true,
            autoCapitalize = false,
            password = true,
            submitLabel = "SIGN IN",
        ) { r ->
            if (r is LightTextEditResult.Submitted && r.text.isNotEmpty()) {
                val secret = r.text
                work("Connecting…") {
                    val (server, budgets) = ActualApp.connect(url, secret)
                    if (budgets.isEmpty()) error("This server has no budgets yet. Make one in Actual first.")
                    navigateTo({ BudgetPickerScreen(it, server, budgets, autoPick = true) }) { done ->
                        if (done == true) goBack(true)
                    }
                }
            }
        }
    }

    @Composable
    override fun Content() {
        Page(
            "Set up",
            bottom = listOf(LightBarButton.Text(text = "SIGN IN", onClick = ::signIn)),
        ) {
            ListRow("Server", url.ifBlank { "Add address" }, onClick = ::editUrl)
            Message(
                "Your Actual server's address, like https://budget.example.com or its Tailscale name. " +
                    "Sign in with an API key from Actual, or the server password.",
                Modifier.padding(top = 2f.gridUnitsAsDp()),
            )
        }
    }
}

/** Picks which budget to use, asking for its encryption password when it has one. */
class BudgetPickerScreen(
    sealedActivity: SealedLightActivity,
    private val server: ActualServer,
    private val budgets: List<RemoteBudget>,
    private val autoPick: Boolean,
) : ActualScreen<Boolean>(sealedActivity) {
    private var tried = false

    override fun willShow() {
        super.willShow()
        if (autoPick && !tried && budgets.size == 1) {
            tried = true
            choose(budgets[0])
        }
    }

    private fun choose(b: RemoteBudget) {
        if (ActualApp.isEncrypted(b)) {
            editText(
                title = "Encryption password for ${b.name}",
                text = "",
                singleLine = true,
                autoCapitalize = false,
                password = true,
                submitLabel = "OPEN",
            ) { r ->
                if (r is LightTextEditResult.Submitted && r.text.isNotEmpty()) download(b, r.text)
            }
        } else {
            download(b, null)
        }
    }

    private fun download(b: RemoteBudget, password: String?) {
        work("Downloading ${b.name}…") {
            ActualApp.chooseBudget(ctx, server, b, password)
            goBack(true)
        }
    }

    @Composable
    override fun Content() {
        Page("Budget") {
            budgets.forEach { b ->
                ListRow(b.name, if (ActualApp.isEncrypted(b)) "encrypted" else null, onClick = { choose(b) })
            }
        }
    }
}

/** Up to 10 categories shown on the home screen, in the order picked. */
class FavoritesScreen(sealedActivity: SealedLightActivity) : ActualScreen<Unit>(sealedActivity) {
    private var groups by mutableStateOf<List<Pair<String, List<Category>>>>(emptyList())
    private var picked by mutableStateOf<List<String>>(emptyList())

    override fun willShow() {
        super.willShow()
        work {
            val q = ActualApp.queries(ctx) ?: return@work
            picked = ActualApp.favoriteIds(ctx)
            groups =
                withContext(Dispatchers.IO) { q.categories() }
                    .filter { !it.hidden && !it.isIncome }
                    .groupBy { it.groupName }
                    .map { it.key to it.value }
        }
    }

    private fun toggle(id: String) {
        val next =
            if (id in picked) picked - id
            else if (picked.size >= ActualApp.MAX_FAVORITES) {
                errorMessage = "You can pick up to ${ActualApp.MAX_FAVORITES}. Unstar one first."
                return
            } else picked + id
        picked = next
        work { ActualApp.setFavorites(ctx, next) }
    }

    @Composable
    override fun Content() {
        Page("Favorites", subtitle = "${picked.size} of ${ActualApp.MAX_FAVORITES}") {
            groups.forEach { (group, cats) ->
                SectionLabel(group)
                cats.forEach { c -> ListRow(c.name, icon = if (c.id in picked) LightIcons.STAR else LightIcons.STAR_OUTLINE, onClick = { toggle(c.id) }) }
            }
        }
    }
}

class SettingsScreen(sealedActivity: SealedLightActivity) : ActualScreen<Unit>(sealedActivity) {
    private var budgetName by mutableStateOf("")
    private var server by mutableStateOf("")
    private var pending by mutableStateOf(0)

    override fun willShow() {
        super.willShow()
        reload()
    }

    private fun reload() =
        work {
            budgetName = ActualApp.budgetName(ctx) ?: ""
            server = ActualApp.serverUrl(ctx) ?: ""
            pending = ActualApp.pendingCount(ctx)
        }

    private fun switchBudget() {
        work("Checking the server…") {
            val (srv, budgets) = ActualApp.savedConnection(ctx)
            navigateTo({ BudgetPickerScreen(it, srv, budgets, autoPick = false) }) { reload() }
        }
    }

    private fun syncNow() {
        work("Syncing…") {
            if (ActualApp.sync(ctx) != SyncResult.DONE) {
                ActualApp.status.value.error?.let { errorMessage = it }
            }
            pending = ActualApp.pendingCount(ctx)
        }
    }

    private fun signOut() {
        navigateTo({
            ConfirmScreen(
                it,
                "Sign out",
                if (pending > 0) "$pending change${if (pending == 1) " hasn't" else "s haven't"} reached your server yet and will be lost. Sign out anyway?"
                else "This removes the server, sign-in and budget copy from this phone. Your budget on the server stays as it is.",
                "SIGN OUT",
            )
        }) { yes ->
            if (yes == true) work("Signing out…") {
                ActualApp.signOut(ctx)
                goBack()
            }
        }
    }

    @Composable
    override fun Content() {
        val status by ActualApp.status.collectAsState()
        Page("Settings") {
            ListRow("Budget", budgetName, onClick = ::switchBudget)
            ListRow("Favorites", onClick = { navigateTo({ FavoritesScreen(it) }) })
            ListRow(
                "Sync now",
                detail =
                    status.error ?: (Fmt.ago(status.lastSyncMillis) + if (pending > 0) " · $pending waiting" else ""),
                onClick = ::syncNow,
            )
            ListRow(
                "Server",
                server.removePrefix("https://").removePrefix("http://"),
                detail = if (status.needsSignIn) "tap to sign in again" else null,
                onClick = { navigateTo({ SetupScreen(it) }) { reload() } },
            )
            ListRow("Sign out", onClick = ::signOut)
        }
    }
}

class ConfirmScreen(
    sealedActivity: SealedLightActivity,
    private val title: String,
    private val message: String,
    private val button: String,
) : ActualScreen<Boolean>(sealedActivity) {
    @Composable
    override fun Content() {
        Page(title, bottom = listOf(LightBarButton.Text(text = button, onClick = { goBack(true) }))) {
            Message(message, Modifier.padding(top = 3f.gridUnitsAsDp()))
        }
    }
}
