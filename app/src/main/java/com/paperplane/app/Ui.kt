package com.paperplane.app

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.app.NotificationManager
import android.os.PowerManager
import android.provider.Settings as SystemSettings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalOverscrollConfiguration
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.paperplane.app.core.*
import kotlinx.coroutines.launch
import java.time.LocalDate

private val Bg = Color(0xFF050805)
private val Green = Color(0xFF5CFF8F)
private val Dim = Color(0xFF3FA864)
private val Line = Color(0xFF2C6B42)
private val Amber = Color(0xFFFFB84D)
private val Red = Color(0xFFFF7A6B)

// ---- Pieces ----

@Composable
private fun T(text: String, color: Color = Green, size: TextUnit = 14.sp, bold: Boolean = false, modifier: Modifier = Modifier, lines: Int = Int.MAX_VALUE) =
    BasicText(text, modifier, TextStyle(color, size, if (bold) FontWeight.Bold else FontWeight.Normal, fontFamily = FontFamily.Monospace),
        maxLines = lines, overflow = TextOverflow.Ellipsis)

private fun Modifier.dashed(color: Color = Line) = drawBehind {
    val w = 1.dp.toPx()
    drawRect(color, Offset(w / 2, w / 2), size.copy(size.width - w, size.height - w), style = Stroke(w, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()))))
}

@Composable
private fun Rule() = Spacer(Modifier.fillMaxWidth().height(1.dp).drawBehind {
    drawLine(Line, Offset(0f, 0f), Offset(size.width, 0f), 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx())))
})

/** Inverts the moment it is touched. No ripple, no fade. */
@Composable
private fun Key(text: String, modifier: Modifier = Modifier, on: Boolean = false, enabled: Boolean = true, color: Color = Green, label: String = text, onClick: () -> Unit) {
    val touch = remember { MutableInteractionSource() }
    val pressed by touch.collectIsPressedAsState()
    val solid = on || pressed
    Box(
        modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).background(if (solid) color else Bg).dashed(if (enabled) color else Line)
            .clickable(touch, null, enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label; selected = on }
            .padding(horizontal = 10.dp),
        Alignment.Center,
    ) { T(text, if (solid) Bg else if (enabled) color else Line, 13.sp, true, lines = 1) }
}

@Composable
private fun <V> Choice(options: List<Pair<String, V>>, value: V, onPick: (V) -> Unit) =
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp)) {
        options.forEach { (name, v) -> Key(name, Modifier.weight(1f), on = v == value) { onPick(v) } }
    }

@Composable
private fun Field(value: String, hint: String, modifier: Modifier = Modifier, number: Boolean = false, bad: Boolean = false, onDone: () -> Unit = {}, onChange: (String) -> Unit) {
    val keyboard = LocalSoftwareKeyboardController.current
    BasicTextField(
        value, onChange, modifier.heightIn(min = 48.dp).dashed(if (bad) Red else Dim).padding(horizontal = 10.dp).semantics { contentDescription = hint },
        textStyle = TextStyle(Green, 14.sp, fontFamily = FontFamily.Monospace), singleLine = true, cursorBrush = SolidColor(Green),
        keyboardOptions = KeyboardOptions(KeyboardCapitalization.Characters, false, if (number) KeyboardType.Number else KeyboardType.Text, ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { onDone(); keyboard?.hide() }),
        decorationBox = { inner -> Box(Modifier.heightIn(min = 48.dp), Alignment.CenterStart) { if (value.isEmpty()) T(hint, Dim, lines = 1); inner() } },
    )
}

private fun Context.go(intent: Intent, app: App) = try { startActivity(intent) } catch (e: ActivityNotFoundException) { app.runner.message.value = "NO APP CAN OPEN THIS" }

// ---- Screens ----

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Screen(app: App) = CompositionLocalProvider(LocalOverscrollConfiguration provides null) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val state by app.store.state.collectAsState()
    val message by app.runner.message.collectAsState()
    BackHandler(tab != 0) { tab = 0 }
    Column(Modifier.fillMaxSize().background(Bg).safeDrawingPadding().padding(horizontal = 12.dp)) {
        Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            T("PAPER PLANE", size = 18.sp, bold = true)
            T(when (state.settings.everyHours) { 0 -> "AUTO OFF"; 12 -> "AUTO 2X/DAY"; else -> "AUTO DAILY" }, Dim, 12.sp)
        }
        Choice(listOf("BOARD" to 0, "LOG" to 1, "CONFIG" to 2), tab) { tab = it; app.runner.message.value = null }
        message?.let { T("! ${it.uppercase()}", Amber, 13.sp, modifier = Modifier.padding(top = 10.dp)) }
        Spacer(Modifier.height(10.dp))
        when (tab) { 0 -> BoardTab(app, state); 1 -> LogTab(app, state); else -> ConfigTab(app, state) }
    }
}

@Composable
private fun BoardTab(app: App, state: AppState) {
    val context = LocalContext.current
    val progress by app.runner.progress.collectAsState()
    val s = state.settings
    val p = progress
    LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
        item(key = "all") {
            if (p != null) Key("CHECKING ${p.code} ${p.index}/${p.total}   [STOP]", Modifier.fillMaxWidth(), color = Amber, label = "Stop checking") { app.runner.stop() }
            else Key("CHECK ALL", Modifier.fillMaxWidth(), enabled = s.destinations.isNotEmpty()) { CheckService.start(context, s.destinations.map { it.code }) }
        }
        item(key = "scope") {
            val range = s.window(LocalDate.now())?.let { "${it.start} > ${it.endInclusive}" } ?: "DATES NOT VALID"
            val trip = if (s.nights == 0) "ONE WAY" else "RETURN ${s.nights}N"
            T("$range\n$trip / ${listOf("NONSTOP", "MAX 1 STOP", "ANY STOPS")[s.maxStops]} / HIDDEN-CITY ${if (s.hiddenCity) "ON" else "OFF"}", Dim, 12.sp)
        }
        if (s.destinations.isEmpty()) item { T("NO DESTINATIONS. ADD ONE IN CONFIG.", Dim) }
        items(s.destinations, key = { it.code }) { d ->
            RouteCard(app, s, d, state.boards[d.code]?.takeIf { it.key == s.boardKey(d.code) }, p)
        }
    }
}

@Composable
private fun RouteCard(app: App, s: Settings, d: Destination, b: Board?, p: Runner.Progress?) {
    val context = LocalContext.current
    var open by rememberSaveable(d.code) { mutableStateOf(false) }
    val f = b?.fare
    val tone = if (b?.deal == true) Amber else Green
    Column(Modifier.fillMaxWidth().dashed(if (b?.deal == true) Amber else Line).padding(12.dp), Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                T("${s.home} > ${d.code}", tone, 18.sp, true, lines = 1)
                if (place(d.code).isNotEmpty()) T(place(d.code), Dim, 12.sp, lines = 1)
            }
            T(f?.let { "$${it.price}" } ?: "----", tone, 26.sp, true)
        }
        if (f != null) {
            T("${shortDate(f.departs)} ${clock(f.departs)}${f.returns?.let { "\nBACK ${shortDate(it)}" } ?: ""}", tone)
            T(describe(f), Dim, 12.sp)
            T(f.airlines.uppercase(), Dim, 12.sp)
            T(when {
                b.deal -> "*** DEAL ***  ${b.usual?.let { "USUAL $$it${off(f.price, it)}" } ?: "UNDER YOUR CAP"}"
                b.usual != null -> "USUAL $${b.usual}${off(f.price, b.usual)}"
                else -> "USUAL PRICE: STILL LEARNING"
            }, tone, 13.sp, b.deal)
            if (f.hiddenCity) T("GET OFF AT ${f.toAirport}. CARRY-ON ONLY.", Dim, 12.sp)
        }
        b?.error?.let { T("! ${it.uppercase()}", Red, 12.sp) }
        T(if (b == null || b.checkedAt == 0L) "NOT CHECKED WITH THESE SETTINGS" else "CHECKED ${stamp(b.checkedAt)}", Dim, 12.sp)
        if (open && b != null && b.months.isNotEmpty()) {
            Rule()
            T("CHEAPEST PER MONTH${if (s.filtered) ", ANY FLIGHT" else ""}", Dim, 12.sp)
            val top = b.months.maxOf { it.second }
            b.months.forEach { (m, price) -> T("${monthName(m)}  ${"$$price".padEnd(6)} ${"#".repeat((price * 14 / top).coerceAtLeast(1))}", Green, 13.sp, lines = 1) }
        }
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp)) {
            Key(if (p?.code == d.code) "..." else "CHECK", Modifier.weight(1f), enabled = p == null, label = "Check ${d.code}") { CheckService.start(context, listOf(d.code)) }
            if (b != null && b.months.isNotEmpty()) Key(if (open) "LESS" else "MONTHS", Modifier.weight(1f), label = "Months for ${d.code}") { open = !open }
            if (f != null) Key("OPEN", Modifier.weight(1f), color = tone, label = "Open fare to ${d.code}") { context.go(browse(f.link), app) }
        }
    }
}

@Composable
private fun LogTab(app: App, state: AppState) {
    val context = LocalContext.current
    if (state.log.isEmpty()) return T("NOTHING YET. CHECKS AND DEALS SHOW UP HERE.", Dim)
    LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
        items(state.log) { l ->
            Rule()
            Row(Modifier.fillMaxWidth().clickable(remember { MutableInteractionSource() }, null, l.link != null) { context.go(browse(l.link!!), app) }.padding(vertical = 14.dp)) {
                T(stamp(l.at), Dim, 12.sp)
                T(l.text.uppercase(), if (l.deal) Amber else Green, 12.sp, l.deal, Modifier.padding(start = 10.dp))
            }
        }
    }
}

@Composable
private fun ConfigTab(app: App, state: AppState) {
    val context = LocalContext.current
    val s = state.settings
    fun set(change: (Settings) -> Settings) {
        app.store.update { it.copy(settings = change(it.settings)) }
        AutoCheckJob.schedule(app)
    }
    /** Takes a 3-letter code as typed and looks up anything longer. */
    fun find(text: String, use: (String) -> Unit) {
        val t = text.trim().uppercase()
        app.runner.message.value = null
        if (t.isEmpty()) return
        if (Regex("[A-Z]{3}").matches(t)) return use(t)
        app.runner.message.value = "LOOKING UP $t"
        app.scope.launch { app.runner.resolve(t)?.let { app.runner.message.value = null; use(it) } }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp), Arrangement.spacedBy(10.dp)) {
        T("HOME AIRPORT: ${s.home} ${place(s.home)}", Dim, 12.sp)
        var home by rememberSaveable { mutableStateOf("") }
        val setHome = { find(home) { c -> if (s.destinations.any { it.code == c }) app.runner.message.value = "$c IS A DESTINATION" else { set { it.copy(home = c) }; home = "" } } }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Field(home, "CITY OR CODE", Modifier.weight(1f), onDone = setHome) { home = it }
            Key("SET", label = "Set home airport", onClick = setHome)
        }

        Rule()
        T("DESTINATIONS / ALWAYS ALERT UNDER $", Dim, 12.sp)
        s.destinations.forEach { d ->
            key(d.code) {
                var cap by rememberSaveable { mutableStateOf(d.cap?.toString() ?: "") }
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { T(d.code, bold = true); if (place(d.code).isNotEmpty()) T(place(d.code), Dim, 12.sp, lines = 1) }
                    Field(cap, "$ ANY", Modifier.width(96.dp), number = true) { v ->
                        cap = v.filter(Char::isDigit).take(5)
                        val n = cap.toIntOrNull()?.takeIf { it > 0 }
                        set { c -> c.copy(destinations = c.destinations.map { if (it.code == d.code) it.copy(cap = n) else it }) }
                    }
                    Key("X", color = Red, label = "Remove ${d.code}") { set { c -> c.copy(destinations = c.destinations.filter { it.code != d.code }) } }
                }
            }
        }
        var add by rememberSaveable { mutableStateOf("") }
        val addIt = {
            find(add) { c ->
                val now = app.store.state.value.settings
                when {
                    c == now.home -> app.runner.message.value = "$c IS YOUR HOME AIRPORT"
                    now.destinations.any { it.code == c } -> app.runner.message.value = "$c IS ALREADY ON THE LIST"
                    else -> { set { it.copy(destinations = it.destinations + Destination(c)) }; add = "" }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Field(add, "CITY OR CODE", Modifier.weight(1f), onDone = addIt) { add = it }
            Key("ADD", label = "Add destination", onClick = addIt)
        }

        Rule()
        T("TRAVEL WITHIN", Dim, 12.sp)
        Choice(listOf("1M" to 1, "3M" to 3, "6M" to 6, "1Y" to 12, "DATES" to 0), s.months) { m ->
            set { c -> if (m == 0 && c.from.isEmpty()) c.copy(months = 0, from = "${LocalDate.now().plusDays(1)}", to = "${LocalDate.now().plusMonths(3)}") else c.copy(months = m) }
        }
        if (s.months == 0) {
            val bad = s.window(LocalDate.now()) == null
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Field(s.from, "FROM YYYY-MM-DD", Modifier.weight(1f), bad = bad) { v -> set { it.copy(from = v.take(10)) } }
                Field(s.to, "TO YYYY-MM-DD", Modifier.weight(1f), bad = bad) { v -> set { it.copy(to = v.take(10)) } }
            }
            if (bad) T("USE YYYY-MM-DD, WITH THE END AFTER THE START AND NOT IN THE PAST", Red, 12.sp)
        }
        if (s.months == 12) T("AIRLINES SELL ABOUT 11 MONTHS AHEAD, SO THAT IS THE LIMIT", Dim, 12.sp)

        Rule()
        T("TRIP", Dim, 12.sp)
        Choice(listOf("ONE WAY" to false, "RETURN" to true), s.nights > 0) { r -> set { it.copy(nights = if (!r) 0 else if (it.nights > 0) it.nights else 14) } }
        if (s.nights > 0) {
            T("NIGHTS AWAY", Dim, 12.sp)
            Choice(listOf(3, 7, 10, 14, 21, 30).map { "$it" to it }, s.nights) { n -> set { it.copy(nights = n) } }
        }
        T("STOPS", Dim, 12.sp)
        Choice(listOf("NONSTOP" to 0, "MAX 1" to 1, "ANY" to 2), s.maxStops) { n -> set { it.copy(maxStops = n) } }
        T("HIDDEN-CITY (SKIPLAGGED) FARES", Dim, 12.sp)
        Choice(listOf("ON" to true, "OFF" to false), s.hiddenCity) { v -> set { it.copy(hiddenCity = v) } }

        Rule()
        T("DEAL = THIS FAR BELOW THE USUAL PRICE", Dim, 12.sp)
        Choice(listOf(20, 30, 40, 50).map { "$it%" to it }, s.margin) { n -> set { it.copy(margin = n) } }
        T("AUTOMATIC CHECK", Dim, 12.sp)
        Choice(listOf("OFF" to 0, "DAILY" to 24, "2X/DAY" to 12), s.everyHours) { n -> set { it.copy(everyHours = n) } }

        Rule()
        var tick by remember { mutableIntStateOf(0) }
        LifecycleResumeEffect(Unit) { tick++; onPauseOrDispose {} }
        val alerts = remember(tick) { context.getSystemService(NotificationManager::class.java).areNotificationsEnabled() }
        val free = remember(tick) { context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName) }
        Key(if (alerts) "NOTIFICATIONS: ON" else "NOTIFICATIONS: BLOCKED. FIX", Modifier.fillMaxWidth(), color = if (alerts) Dim else Red) {
            context.go(Intent(SystemSettings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(SystemSettings.EXTRA_APP_PACKAGE, context.packageName), app)
        }
        Key(if (free) "BATTERY: UNRESTRICTED" else "BATTERY: MAY DELAY CHECKS", Modifier.fillMaxWidth(), color = Dim) {
            context.go(Intent(SystemSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS), app)
        }
        T("V${BuildConfig.VERSION_NAME} / FARES FROM SKIPLAGGED", Dim, 12.sp)
    }
}
