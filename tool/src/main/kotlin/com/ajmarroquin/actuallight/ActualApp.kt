package com.ajmarroquin.actuallight

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.ajmarroquin.actuallight.core.Account
import com.ajmarroquin.actuallight.core.ActualServer
import com.ajmarroquin.actuallight.core.BudgetKey
import com.ajmarroquin.actuallight.core.BudgetQueries
import com.ajmarroquin.actuallight.core.BudgetResetException
import com.ajmarroquin.actuallight.core.BudgetStore
import com.ajmarroquin.actuallight.core.Category
import com.ajmarroquin.actuallight.core.Months
import com.ajmarroquin.actuallight.core.NightlySync
import com.ajmarroquin.actuallight.core.RemoteBudget
import com.ajmarroquin.actuallight.core.ServerException
import com.thelightphone.sdk.LightJobState
import com.thelightphone.sdk.LightWork
import com.thelightphone.sdk.SealedLightContext
import java.io.File
import java.time.LocalDate
import java.time.ZonedDateTime
import kotlin.time.toKotlinDuration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class SyncStatus(
    val syncing: Boolean = false,
    val lastSyncMillis: Long = 0,
    val error: String? = null,
    val needsSignIn: Boolean = false,
    /** Bumped whenever the local budget changes, so screens reload. */
    val version: Long = 0,
)

enum class SyncResult { DONE, NOT_SET_UP, SIGN_IN, FAILED }

data class FavoriteLine(val category: Category, val balance: Long)

/** A transaction being entered: carried from the amount pad through to Review. */
data class Draft(
    val categoryId: String? = null,
    val amount: Long = 0,
    val payeeId: String? = null,
    val newPayeeName: String? = null,
    val accountId: String? = null,
    val date: LocalDate = LocalDate.now(),
)

/** Everything the screens need: settings, the local budget, and syncing. */
object ActualApp {
    private val K_SERVER = stringPreferencesKey("server_url")
    private val K_TOKEN = stringPreferencesKey("token_sealed")
    private val K_FILE = stringPreferencesKey("budget_file_id")
    private val K_NAME = stringPreferencesKey("budget_name")
    private val K_KEY_ID = stringPreferencesKey("key_id")
    private val K_KEY = stringPreferencesKey("key_sealed")
    private val K_LAST_SYNC = longPreferencesKey("last_sync")

    private fun favKey(fileId: String) = stringPreferencesKey("favorites_$fileId")

    private fun acctKey(fileId: String) = stringPreferencesKey("account_use_$fileId")

    const val MAX_FAVORITES = 10

    /**
     * The nightly sync. It keeps the key of the job that used to run every 15 minutes, so phones
     * with that schedule move to the new one by themselves, even before the app is opened.
     */
    const val NIGHTLY_JOB = "sync"
    const val UPLOAD_JOB = "upload"

    private const val JUST_SYNCED_MS = 60_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private var store: BudgetStore? = null
    private var storeFileId: String? = null
    @Volatile private var away = false

    private val _status = MutableStateFlow(SyncStatus())
    val status: StateFlow<SyncStatus> = _status

    private fun bump() {
        _status.update { it.copy(version = it.version + 1) }
    }

    private suspend fun prefs(ctx: SealedLightContext): Preferences = ctx.dataStore.data.first()

    suspend fun isSetUp(ctx: SealedLightContext): Boolean {
        val p = prefs(ctx)
        val file = p[K_FILE] ?: return false
        return p[K_SERVER] != null && BudgetStore.exists(budgetDir(ctx, file))
    }

    suspend fun serverUrl(ctx: SealedLightContext): String? = prefs(ctx)[K_SERVER]

    suspend fun budgetName(ctx: SealedLightContext): String? = prefs(ctx)[K_NAME]

    private fun budgetDir(ctx: SealedLightContext, fileId: String) =
        File(ctx.filesDir, "budgets/" + fileId.replace(Regex("[^A-Za-z0-9-]"), "_"))

    /** Opens (once) the local copy of the chosen budget. Call off the main thread. */
    private suspend fun openStore(ctx: SealedLightContext): BudgetStore? {
        val file = prefs(ctx)[K_FILE] ?: return null
        store?.let { if (storeFileId == file) return it }
        store?.close()
        val dir = budgetDir(ctx, file)
        if (!BudgetStore.exists(dir)) return null
        return BudgetStore.open(dir) { AndroidDb(it) }.also {
            store = it
            storeFileId = file
        }
    }

    suspend fun queries(ctx: SealedLightContext): BudgetQueries? =
        withContext(Dispatchers.IO) { openStore(ctx)?.let { BudgetQueries(it) } }

    private suspend fun serverFromPrefs(ctx: SealedLightContext): ActualServer? {
        val p = prefs(ctx)
        val url = p[K_SERVER] ?: return null
        val token = p[K_TOKEN]?.let { String(SecretBox.open(it), Charsets.UTF_8) } ?: return null
        return ActualServer(url, token)
    }

    private suspend fun keyFromPrefs(ctx: SealedLightContext): BudgetKey? {
        val p = prefs(ctx)
        val id = p[K_KEY_ID] ?: return null
        val sealed = p[K_KEY] ?: return null
        return BudgetKey(id, SecretBox.open(sealed))
    }

    // ------------------------------------------------------------------ setup

    /**
     * Checks the address and signs in. [secret] is an API key (starts with "actual_") or the
     * server password. Returns the server, holding its token, and the budgets it can see.
     */
    suspend fun connect(url: String, secret: String): Pair<ActualServer, List<RemoteBudget>> =
        withContext(Dispatchers.IO) {
            val clean = normalizeUrl(url)
            val server = ActualServer(clean)
            try {
                server.info()
            } catch (e: Exception) {
                throw friendly(e, "Couldn't reach an Actual server at that address.")
            }
            val s = secret.trim()
            try {
                if (s.startsWith("actual_")) server.token = s else server.login(secret)
                server to server.listBudgets()
            } catch (e: ServerException) {
                throw IllegalStateException(
                    if (s.startsWith("actual_")) "The server didn't accept that API key."
                    else "The server didn't accept that password."
                )
            }
        }

    fun normalizeUrl(url: String): String {
        var u = url.trim().trimEnd('/')
        if (!u.startsWith("http://") && !u.startsWith("https://")) u = "https://$u"
        return u
    }

    /** True when the budget needs its encryption password. */
    fun isEncrypted(budget: RemoteBudget) = budget.encryptKeyId != null

    /**
     * Downloads the budget and saves the settings. [encryptionPassword] is needed for encrypted
     * budgets; only the key derived from it is kept, wrapped by the Keystore.
     */
    suspend fun chooseBudget(
        ctx: SealedLightContext,
        server: ActualServer,
        budget: RemoteBudget,
        encryptionPassword: String?,
    ) =
        withContext(Dispatchers.IO) {
            lock.withLock {
                var key: BudgetKey? = null
                if (budget.encryptKeyId != null) {
                    val info = server.getKey(budget.fileId) ?: error("The server has no key for this budget.")
                    key = BudgetKey.derive(
                        encryptionPassword ?: error("This budget needs its encryption password."),
                        info.id,
                        info.salt,
                        info.test ?: error("The server has no key check for this budget."),
                    )
                }
                store?.close()
                store = null
                val dir = budgetDir(ctx, budget.fileId)
                val s =
                    try {
                        BudgetStore.download(server, budget.fileId, key, dir) { AndroidDb(it) }
                    } catch (e: Exception) {
                        throw friendly(e, "Couldn't download the budget.")
                    }
                store = s
                storeFileId = budget.fileId
                ctx.dataStore.edit {
                    it[K_SERVER] = server.baseUrl
                    it[K_TOKEN] = SecretBox.seal(server.token!!.toByteArray(Charsets.UTF_8))
                    it[K_FILE] = budget.fileId
                    it[K_NAME] = s.meta.budgetName
                    if (key != null) {
                        it[K_KEY_ID] = key.id
                        it[K_KEY] = SecretBox.seal(key.raw)
                    } else {
                        it.remove(K_KEY_ID)
                        it.remove(K_KEY)
                    }
                    it[K_LAST_SYNC] = System.currentTimeMillis()
                }
                _status.value = SyncStatus(lastSyncMillis = System.currentTimeMillis(), version = _status.value.version + 1)
            }
            ensureNightlyJob(ctx)
        }

    /** Forgets the server, token, key and local budget copies on this phone. */
    suspend fun signOut(ctx: SealedLightContext) =
        withContext(Dispatchers.IO) {
            lock.withLock {
                store?.close()
                store = null
                storeFileId = null
                File(ctx.filesDir, "budgets").deleteRecursively()
                ctx.dataStore.edit { it.clear() }
                _status.value = SyncStatus(version = _status.value.version + 1)
            }
            LightWork.cancel(ctx, NIGHTLY_JOB)
            LightWork.cancel(ctx, UPLOAD_JOB)
        }

    // ------------------------------------------------------------------ sync

    /**
     * Syncs because the app was opened. It keeps going in the background if the caller stops
     * waiting for it.
     */
    fun syncOnOpen(ctx: SealedLightContext): Deferred<SyncResult> =
        scope.async {
            ensureNightlyJob(ctx)
            sync(ctx)
        }

    /** The app went out of sight, so coming back to it counts as opening it. */
    fun left() {
        away = true
    }

    /**
     * True once after coming back to the app, unless it synced moments ago: the phone's keyboard
     * is its own app, so typing a payee also looks like leaving and coming back.
     */
    fun cameBack(): Boolean {
        val back = away
        away = false
        return back && System.currentTimeMillis() - _status.value.lastSyncMillis !in 0 until JUST_SYNCED_MS
    }

    /**
     * Syncs once, after any sync already running. With [onlyToSend] it does nothing when the
     * server already has every change. [inBackground] gives up sooner on a server that doesn't
     * answer, as nobody is waiting and the radio is on.
     */
    suspend fun sync(
        ctx: SealedLightContext,
        onlyToSend: Boolean = false,
        inBackground: Boolean = false,
    ): SyncResult =
        withContext(Dispatchers.IO) {
            val result = lock.withLock { syncLocked(ctx, onlyToSend, inBackground) }
            if (result == SyncResult.FAILED) ensureUploadJob(ctx)
            result
        }

    private suspend fun syncLocked(ctx: SealedLightContext, onlyToSend: Boolean, inBackground: Boolean): SyncResult {
        try {
            val s = openStore(ctx) ?: return SyncResult.NOT_SET_UP
            if (onlyToSend && s.pendingChanges() == 0) return SyncResult.DONE
            val server = serverFromPrefs(ctx) ?: return SyncResult.NOT_SET_UP
            if (inBackground) {
                server.connectTimeoutMs = 8_000
                server.readTimeoutMs = 20_000
            }
            val key = keyFromPrefs(ctx)
            _status.update { it.copy(syncing = true) }
            try {
                s.sync(server, key)
            } catch (e: BudgetResetException) {
                // Someone reset sync or changed the key in Actual: start from a fresh copy.
                // Changes not yet sent are re-applied to the new copy first.
                val pending = s.messagesSince(s.meta.lastSyncedTimestamp ?: "")
                    .filter { it.timestamp.node == s.clock.node }
                s.close()
                store = null
                val fresh = BudgetStore.download(server, s.meta.cloudFileId, key, s.dir) { AndroidDb(it) }
                store = fresh
                if (pending.isNotEmpty()) {
                    fresh.change(pending.map { it.msg })
                    fresh.sync(server, key)
                }
            }
            val now = System.currentTimeMillis()
            ctx.dataStore.edit { it[K_LAST_SYNC] = now }
            _status.update { it.copy(syncing = false, lastSyncMillis = now, error = null, needsSignIn = false, version = it.version + 1) }
            return SyncResult.DONE
        } catch (e: CancellationException) {
            _status.update { it.copy(syncing = false) }
            throw e
        } catch (e: Exception) {
            val signIn = e is ServerException && (e.status == 401 || e.status == 403)
            _status.update {
                it.copy(
                    syncing = false,
                    error = if (signIn) "Sign in again in Settings" else friendlyMessage(e) ?: "Couldn't sync",
                    needsSignIn = signIn,
                )
            }
            return if (signIn) SyncResult.SIGN_IN else SyncResult.FAILED
        }
    }

    // ------------------------------------------------------------------ background jobs

    private fun isQueued(state: LightJobState) = state is LightJobState.Enqueued || state is LightJobState.Running

    /** Schedules the nightly sync if it isn't already. Its first run only sets the time. */
    private suspend fun ensureNightlyJob(ctx: SealedLightContext) {
        if (isSetUp(ctx) && !isQueued(LightWork.getState(ctx, NIGHTLY_JOB))) scheduleNightly(ctx)
    }

    private fun scheduleNightly(ctx: SealedLightContext, retry: Boolean = false) {
        LightWork.enqueuePeriodic(ctx, NIGHTLY_JOB, NightlySync.untilNext(ZonedDateTime.now(), retry).toKotlinDuration())
    }

    /** One run of the nightly job: syncs if it's due, then sets when to run next. */
    suspend fun runNightly(ctx: SealedLightContext) {
        val due = isSetUp(ctx) && NightlySync.isDue(ZonedDateTime.now(), prefs(ctx)[K_LAST_SYNC] ?: 0)
        val result = if (due) sync(ctx, inBackground = true) else SyncResult.DONE
        scheduleNightly(ctx, retry = result == SyncResult.FAILED)
    }

    /** Queues sending changes the server doesn't have yet, if there are any and it isn't queued. */
    private suspend fun ensureUploadJob(ctx: SealedLightContext) {
        if (pendingCount(ctx) > 0 && !isQueued(LightWork.getState(ctx, UPLOAD_JOB))) LightWork.enqueue(ctx, UPLOAD_JOB)
    }

    suspend fun loadLastSync(ctx: SealedLightContext) {
        val t = prefs(ctx)[K_LAST_SYNC] ?: 0
        _status.update { if (it.lastSyncMillis == 0L) it.copy(lastSyncMillis = t) else it }
    }

    /** How many changes made on this phone the server hasn't confirmed yet. */
    suspend fun pendingCount(ctx: SealedLightContext): Int =
        withContext(Dispatchers.IO) { runCatching { openStore(ctx)?.pendingChanges() ?: 0 }.getOrDefault(0) }

    /** Lists budgets again with the saved sign-in, for switching budgets in Settings. */
    suspend fun savedConnection(ctx: SealedLightContext): Pair<ActualServer, List<RemoteBudget>> =
        withContext(Dispatchers.IO) {
            val server = serverFromPrefs(ctx) ?: error("Sign in again first")
            try {
                server to server.listBudgets()
            } catch (e: ServerException) {
                throw IllegalStateException("The server didn't accept the saved sign-in. Sign in again.")
            } catch (e: Exception) {
                throw friendly(e, "Couldn't reach the server.")
            }
        }

    suspend fun currentFileId(ctx: SealedLightContext): String? = prefs(ctx)[K_FILE]

    // ------------------------------------------------------------------ favorites and accounts

    suspend fun favoriteIds(ctx: SealedLightContext): List<String> {
        val file = prefs(ctx)[K_FILE] ?: return emptyList()
        return prefs(ctx)[favKey(file)]?.split(',')?.filter { it.isNotBlank() } ?: emptyList()
    }

    suspend fun setFavorites(ctx: SealedLightContext, ids: List<String>) {
        val file = prefs(ctx)[K_FILE] ?: return
        ctx.dataStore.edit { it[favKey(file)] = ids.take(MAX_FAVORITES).joinToString(",") }
        bump()
    }

    /** Favorites in the order chosen, with this month's Balance column. */
    suspend fun favoriteLines(ctx: SealedLightContext): List<FavoriteLine> =
        withContext(Dispatchers.IO) {
            val q = queries(ctx) ?: return@withContext emptyList()
            val ids = favoriteIds(ctx)
            val cats = q.categories().associateBy { it.id }
            val balances = q.envelopeBalances(Months.of(LocalDate.now()))
            ids.mapNotNull { id -> cats[id]?.let { FavoriteLine(it, balances[id] ?: 0) } }
        }

    private suspend fun accountUse(ctx: SealedLightContext): Map<String, Int> {
        val file = prefs(ctx)[K_FILE] ?: return emptyMap()
        return prefs(ctx)[acctKey(file)]
            ?.split(',')
            ?.mapNotNull { p -> p.split(':').takeIf { it.size == 2 }?.let { it[0] to (it[1].toIntOrNull() ?: 0) } }
            ?.toMap() ?: emptyMap()
    }

    /** The account used most from this phone, or the first open budget account. */
    suspend fun defaultAccount(ctx: SealedLightContext, accounts: List<Account>): Account? {
        val usable = accounts.filter { !it.closed }
        val use = accountUse(ctx)
        return usable.filter { (use[it.id] ?: 0) > 0 }.maxByOrNull { use[it.id] ?: 0 }
            ?: usable.firstOrNull { !it.offbudget }
            ?: usable.firstOrNull()
    }

    private suspend fun countAccountUse(ctx: SealedLightContext, accountId: String) {
        val file = prefs(ctx)[K_FILE] ?: return
        val use = accountUse(ctx).toMutableMap()
        use[accountId] = (use[accountId] ?: 0) + 1
        ctx.dataStore.edit { it[acctKey(file)] = use.entries.joinToString(",") { e -> "${e.key}:${e.value}" } }
    }

    // ------------------------------------------------------------------ adding

    /**
     * Saves the transaction to the phone's copy right away (so it counts even offline), then sends
     * it. The upload job does the same if that fails or the app is closed first. Returns the category's new balance.
     */
    suspend fun save(ctx: SealedLightContext, d: Draft): Long =
        withContext(Dispatchers.IO) {
            val q = queries(ctx) ?: error("No budget on this phone yet")
            val account = d.accountId ?: error("Pick an account")
            val payee = d.payeeId ?: d.newPayeeName?.takeIf { it.isNotBlank() }?.let { name ->
                q.payees().firstOrNull { it.name.equals(name.trim(), ignoreCase = true) }?.id
                    ?: q.addPayee(name.trim())
            }
            q.addTransaction(
                accountId = account,
                categoryId = d.categoryId,
                amount = d.amount,
                date = Months.day(d.date),
                payeeId = payee,
            )
            countAccountUse(ctx, account)
            bump()
            LightWork.enqueue(ctx, UPLOAD_JOB)
            scope.launch { sync(ctx, onlyToSend = true) }
            d.categoryId?.let { q.envelopeBalances(Months.of(LocalDate.now()))[it] } ?: 0
        }

    // ------------------------------------------------------------------ messages

    private fun friendly(e: Exception, fallback: String): Exception =
        IllegalStateException(friendlyMessage(e) ?: fallback, e)

    fun friendlyMessage(e: Throwable): String? =
        when (e) {
            is com.ajmarroquin.actuallight.core.WrongPasswordException -> "That encryption password isn't right."
            is java.net.UnknownHostException -> "Couldn't find that server. Check the address and that Tailscale is on."
            is java.net.ConnectException -> "Couldn't connect to the server."
            is java.net.SocketTimeoutException -> "The server took too long to answer."
            is javax.net.ssl.SSLException -> "The server's secure connection didn't work."
            is java.io.IOException -> "No connection to the server."
            is IllegalStateException, is IllegalArgumentException -> e.message
            else -> e.message
        }
}
