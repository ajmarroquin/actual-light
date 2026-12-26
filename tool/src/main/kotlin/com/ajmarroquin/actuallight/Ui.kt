package com.ajmarroquin.actuallight

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightBottomBar
import com.thelightphone.sdk.ui.LightFullscreenModal
import com.thelightphone.sdk.ui.LightIcon
import com.thelightphone.sdk.ui.LightIconConfiguration
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightScrollView
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTheme
import com.thelightphone.sdk.ui.LightThemeController
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.LightTopBar
import com.thelightphone.sdk.ui.LightTopBarCenter
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.lightClickable
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Shared plumbing for every screen: a coroutine scope, a busy message and an error modal. */
abstract class ActualScreen<R>(sealedActivity: SealedLightActivity) : SimpleLightScreen<R>(sealedActivity) {
    protected val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** Shown in place of the content while something slow runs, like a download. */
    protected var busy by mutableStateOf<String?>(null)
    protected var errorMessage by mutableStateOf<String?>(null)

    override fun onScreenDestroy() {
        scope.cancel()
    }

    protected val ctx get() = lightContext

    /** Coming back to the app on any screen syncs it. Home does this its own way. */
    override fun willShow() {
        if (ActualApp.cameBack()) ActualApp.syncOnOpen(ctx)
    }

    override fun onAppPause() = ActualApp.left()

    /** Runs [block], showing [busyText] meanwhile and any failure in the error modal. */
    protected fun work(busyText: String? = null, block: suspend () -> Unit) {
        scope.launch {
            busy = busyText
            try {
                block()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                errorMessage = ActualApp.friendlyMessage(e) ?: "Something went wrong"
            } finally {
                busy = null
            }
        }
    }

    @Composable
    protected fun Page(
        title: String,
        subtitle: String? = null,
        back: Boolean = true,
        right: LightBarButton? = null,
        bottom: List<LightBarButton?> = emptyList(),
        scroll: Boolean = true,
        message: String? = null,
        content: @Composable ColumnScope.() -> Unit,
    ) {
        val themeColors by LightThemeController.colors.collectAsState()
        LightTheme(colors = themeColors) {
            Box(Modifier.fillMaxSize()) {
                Column(Modifier.fillMaxSize().background(LightThemeTokens.colors.background)) {
                    LightTopBar(
                        leftButton =
                            if (back) LightBarButton.LightIcon(icon = LightIcons.BACK, onClick = { goBack() })
                            else null,
                        center =
                            if (subtitle != null) LightTopBarCenter.TwoLineDetail(title, subtitle)
                            else LightTopBarCenter.Text(title),
                        rightButton = right,
                        modifier = Modifier.padding(bottom = 1f.gridUnitsAsDp()),
                    )
                    val b = busy ?: message
                    if (b != null) {
                        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                            Message(b)
                        }
                    } else if (scroll) {
                        LightScrollView(
                            modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 1f.gridUnitsAsDp())
                        ) {
                            content()
                        }
                    } else {
                        Column(
                            Modifier.weight(1f).fillMaxWidth().padding(horizontal = 1f.gridUnitsAsDp())
                        ) {
                            content()
                        }
                    }
                    if (bottom.isNotEmpty() && b == null) LightBottomBar(bottom)
                }
                errorMessage?.let { LightFullscreenModal(message = it, onClose = { errorMessage = null }) }
            }
        }
    }
}

@Composable
fun Message(text: String, modifier: Modifier = Modifier) {
    LightText(
        text = text,
        variant = LightTextVariant.Copy,
        align = TextAlign.Center,
        modifier = modifier.fillMaxWidth().padding(horizontal = 1f.gridUnitsAsDp()),
    )
}

/** A tappable list row: a label on the left and an optional value on the right. */
@Composable
fun ListRow(
    label: String,
    value: String? = null,
    detail: String? = null,
    dim: Boolean = false,
    icon: LightIconConfiguration? = null,
    onClick: (() -> Unit)? = null,
) {
    val m = Modifier.fillMaxWidth()
    Column(
        (if (onClick != null) m.lightClickable(onClick = onClick) else m)
            .padding(vertical = 0.6f.gridUnitsAsDp())
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            LightText(
                text = label,
                variant = LightTextVariant.Copy,
                lighten = dim,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (value != null) {
                LightText(
                    text = value,
                    variant = LightTextVariant.Copy,
                    lighten = dim,
                    maxLines = 1,
                    modifier = Modifier.padding(start = 1f.gridUnitsAsDp()),
                )
            }
            if (icon != null) {
                LightIcon(icon = icon, modifier = Modifier.padding(start = 1f.gridUnitsAsDp()))
            }
        }
        if (detail != null) {
            LightText(
                text = detail,
                variant = LightTextVariant.Detail,
                lighten = true,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun SectionLabel(text: String) {
    LightText(
        text = text,
        variant = LightTextVariant.Detail,
        lighten = true,
        modifier = Modifier.padding(top = 1f.gridUnitsAsDp(), bottom = 0.25f.gridUnitsAsDp()),
    )
}

object Fmt {
    /** Amounts are in cents, as Actual stores them. */
    fun money(cents: Long, plus: Boolean = false): String {
        val sign = if (cents < 0) "-" else if (plus && cents > 0) "+" else ""
        val abs = kotlin.math.abs(cents)
        return sign + "$" + String.format(Locale.US, "%,d.%02d", abs / 100, abs % 100)
    }

    fun day(d: LocalDate, today: LocalDate = LocalDate.now()): String =
        when (d) {
            today -> "Today"
            today.minusDays(1) -> "Yesterday"
            else -> d.format(DateTimeFormatter.ofPattern("EEE, MMM d", Locale.US))
        }

    fun ago(millis: Long, now: Long = System.currentTimeMillis()): String {
        if (millis <= 0) return "not synced yet"
        val min = (now - millis) / 60_000
        return when {
            min < 1 -> "synced just now"
            min < 60 -> "synced $min min ago"
            min < 60 * 24 -> "synced ${min / 60} h ago"
            else -> "synced ${min / (60 * 24)} d ago"
        }
    }

    /** Actual stores dates as yyyymmdd numbers. */
    fun fromDay(day: Int): LocalDate = LocalDate.of(day / 10000, (day / 100) % 100, day % 100)
}
