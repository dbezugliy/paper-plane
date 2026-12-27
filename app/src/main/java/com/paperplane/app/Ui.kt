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
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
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
import kotlin.math.roundToInt

private val Bg = Color(0xFF050805)

/** Every shade comes from the one color picked in CONFIG, lightened where needed to stay readable on black. */
private class Colors(hue: Int, strength: Int) {
    private val h = hue.toFloat()
    private val s = strength / 100f
    val main = readable(Color.hsv(h, s, 1f), 0.40f)
    val dim = readable(Color.hsv(h, s * 0.97f, 0.66f), 0.24f)
    val line = readable(Color.hsv(h, s * 0.92f, 0.42f), 0.09f)
    /** Deals must stand out, so they turn blue when the screen itself is orange or yellow. */
    val deal = if (hue in 20..65 && strength > 25) Color(0xFF5CD6FF) else Color(0xFFFFB84D)

    private fun readable(c: Color, least: Float): Color {
        var mix = 0f
        while (lerp(c, Color.White, mix).luminance() < least && mix < 1f) mix += 0.02f
        return lerp(c, Color.White, mix)
    }
}
private var colors by mutableStateOf(Colors(141, 64))
fun showColors(s: Settings) { colors = Colors(s.hue, s.strength) }

private val Green get() = colors.main
private val Dim get() = colors.dim
private val Line get() = colors.line
private val Amber get() = colors.deal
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

/** A bar to tap or slide along. [onMove] follows the finger, [onDone] saves. */
@Composable
private fun Bar(label: String, shades: List<Color>, at: Float, onMove: (Float) -> Unit, onDone: () -> Unit) {
    val move by rememberUpdatedState(onMove)
    val done by rememberUpdatedState(onDone)
    Box(Modifier.fillMaxWidth().height(48.dp).semantics { contentDescription = label }
        .pointerInput(Unit) { detectTapGestures { move((it.x / size.width).coerceIn(0f, 1f)); done() } }
        .pointerInput(Unit) { detectHorizontalDragGestures(onDragEnd = { done() }, onDragCancel = { done() }) { c, _ -> c.consume(); move((c.position.x / size.width).coerceIn(0f, 1f)) } }
        .drawBehind {
            drawRect(Brush.horizontalGradient(shades), Offset(0f, 8.dp.toPx()), size.copy(height = size.height - 16.dp.toPx()))
            val x = (at * size.width).coerceIn(3.dp.toPx(), size.width - 3.dp.toPx())
            drawRect(Bg, Offset(x - 3.dp.toPx(), 0f), size.copy(width = 6.dp.toPx()))
            drawRect(Color.White, Offset(x - 1.dp.toPx(), 0f), size.copy(width = 2.dp.toPx()))
        })
}

@Composable
private fun Stepper(name: String, value: Int, modifier: Modifier, onChange: (Int) -> Unit) = Column(modifier, Arrangement.spacedBy(4.dp)) {
    T(name, Dim, 12.sp)
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Key("-", label = "$name: fewer", enabled = value > 1) { onChange(value - 1) }
        T("$value", bold = true, size = 18.sp)
        Key("+", label = "$name: more", enabled = value < 60) { onChange(value + 1) }
    }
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
            val range = s.window(LocalDate.now())?.let { "${shortDate("${it.start}")} > ${shortDate("${it.endInclusive}")}" } ?: "DATES NOT VALID"
            val trip = if (!s.roundTrip) "ONE WAY" else "RETURN ${if (s.anyLength) "${s.nightsMin}-${s.nightsMax}" else "${s.nights}"} NIGHTS"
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
    val v = Deals.judge(s, d, b)
    val tone = if (v.deal) Amber else Green
    Column(Modifier.fillMaxWidth().dashed(if (v.deal) Amber else Line).padding(12.dp), Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                T("${s.home} > ${d.code}", tone, 18.sp, true, lines = 1)
                if (place(d.code).isNotEmpty()) T(place(d.code), Dim, 12.sp, lines = 1)
            }
            T(f?.let { "$${it.price}" } ?: "----", tone, 26.sp, true)
        }
        if (f != null) {
            T("LEAVE ${moment(f.departs)}${f.returns?.let { "\nBACK  ${moment(it)}\n${f.nights} NIGHTS" } ?: ""}", tone, 13.sp)
            T(describe(f), Dim, 12.sp)
            T(f.airlines.uppercase() + (f.flights?.let { "\n$it" } ?: ""), Dim, 12.sp)
            T(when {
                v.usual == null -> if (v.deal) "*** DEAL ***  UNDER YOUR $${d.cap}" else "USUAL PRICE: STILL LEARNING"
                else -> "${if (v.deal) "*** DEAL ***  " else ""}${if (v.own) "MY USUAL" else "USUAL"} $${v.usual}${off(f.price, v.usual)}"
            }, tone, 13.sp, v.deal)
            if (f.hiddenCity) T("GET OFF AT ${f.toAirport}${f.ticketTo?.let { ", TICKET GOES ON TO $it" } ?: ""}. CARRY-ON ONLY.", Dim, 12.sp)
        }
        b?.error?.let { T("! ${it.uppercase()}", Red, 12.sp) }
        T(if (b == null || b.checkedAt == 0L) "NOT CHECKED WITH THESE SETTINGS" else "CHECKED ${stamp(b.checkedAt)}", Dim, 12.sp)
        if (open) {
            Rule()
            UsualPrice(app, s, d, b, v)
        }
        if (open && b != null && b.months.isNotEmpty()) {
            Rule()
            T("CHEAPEST PER MONTH${if (s.roundTrip) ", ${s.nights} NIGHTS" else ""}${if (s.filtered) ", ANY FLIGHT" else ""}", Dim, 12.sp)
            val top = b.months.maxOf { it.second }
            b.months.forEach { (m, price) -> T("${monthName(m)}  ${"$$price".padEnd(6)} ${"#".repeat((price * 14 / top).coerceAtLeast(1))}", Green, 13.sp, lines = 1) }
        }
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp)) {
            Key(if (p?.code == d.code) "..." else "CHECK", Modifier.weight(1f), enabled = p == null, label = "Check ${d.code}") { CheckService.start(context, listOf(d.code)) }
            Key(if (open) "CLOSE" else "DETAILS", Modifier.weight(1f), label = "Details for ${d.code}") { open = !open }
        }
        if (f != null) {
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp)) {
                Key("SKIPLAGGED", Modifier.weight(1f), color = tone, label = "Open ${d.code} on Skiplagged") { context.go(browse(f.link), app) }
                Key("GOOGLE", Modifier.weight(1f), color = tone, label = "Open ${d.code} on Google Flights") { context.go(browse(googleFlights(s.home, d.code, f)), app) }
            }
            if (f.ticketTo == null && (f.hiddenCity || f.separateTickets)) T("GOOGLE MAY NOT SHOW THIS PRICE: ${if (f.hiddenCity) "IT IS A HIDDEN-CITY FARE" else "IT COMBINES SEPARATE TICKETS"}", Dim, 12.sp)
        }
    }
}

/** Says where the usual price comes from, and lets the user put in their own. */
@Composable
private fun UsualPrice(app: App, s: Settings, d: Destination, b: Board?, v: Deals.Verdict) {
    val trip = if (s.roundTrip) "${s.nights}-NIGHT RETURN" else "ONE WAY"
    T("USUAL PRICE, $trip", Dim, 12.sp)
    val k = b?.basis
    val from = b?.fare?.date?.let { "${shortDate("${it.minusDays(Deals.SEASON)}").drop(4).substringBefore(",")} - ${shortDate("${it.plusDays(Deals.SEASON)}").drop(4).substringBefore(",")}" }
    T(when {
        k == null || b.usual == null -> if (s.filtered) "NOT KNOWN YET. IT NEEDS ${Deals.LIVE_DAYS_NEEDED} DAYS OF CHECKS WITH THESE FILTERS." else "NOT KNOWN YET. RUN A CHECK."
        k.live -> "$${b.usual} IS THE MIDDLE OF THE BEST PRICES FROM ${k.days} DAYS OF CHECKS. LOWEST $${k.low}, HIGHEST $${k.high}."
        else -> "$${b.usual} IS THE MIDDLE OF ${k.count} PRICES FOR LEAVING $from, FROM ${if (k.days == 1) "1 DAY" else "${k.days} DAYS"} OF CHECKS. LOWEST $${k.low}, HIGHEST $${k.high}."
    }, Green, 12.sp)
    v.usual?.let { T("DEAL AT $${it * (100 - s.margin) / 100} OR LESS (${s.margin}% OFF $$it)${d.cap?.let { c -> ", OR UNDER $$c" } ?: ""}", Green, 12.sp) }
    var own by rememberSaveable(d.code, s.roundTrip) { mutableStateOf(d.own(s)?.toString() ?: "") }
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
        T("OR USE MY OWN:", Dim, 12.sp, modifier = Modifier.weight(1f))
        Field(own, "$ AUTO", Modifier.width(110.dp), number = true) { t ->
            own = t.filter(Char::isDigit).take(5)
            val n = own.toIntOrNull()?.takeIf { it > 0 }
            app.store.update { st -> st.copy(settings = st.settings.copy(destinations = st.settings.destinations.map { if (it.code == d.code) it.withOwn(s, n) else it })) }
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
        Choice(listOf("ONE WAY" to false, "RETURN" to true), s.roundTrip) { r ->
            set { if (!r) it.copy(nightsMin = 0, nightsMax = 0) else if (it.roundTrip) it else it.copy(nightsMin = 5, nightsMax = 9) }
        }
        if (s.roundTrip) {
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(20.dp)) {
                Stepper("NIGHTS, AT LEAST", s.nightsMin, Modifier.weight(1f)) { n -> set { it.copy(nightsMin = n, nightsMax = maxOf(n, it.nightsMax)) } }
                Stepper("NIGHTS, AT MOST", s.nightsMax, Modifier.weight(1f)) { n -> set { it.copy(nightsMax = n, nightsMin = minOf(n, it.nightsMin)) } }
            }
            T(if (s.anyLength) "FINDS THE CHEAPEST STAY FROM ${s.nightsMin} TO ${s.nightsMax} NIGHTS" else "EXACTLY ${s.nights} NIGHTS", Dim, 12.sp)
        }
        T("STOPS", Dim, 12.sp)
        Choice(listOf("NONSTOP" to 0, "MAX 1" to 1, "ANY" to 2), s.maxStops) { n -> set { it.copy(maxStops = n) } }
        T("HIDDEN-CITY (SKIPLAGGED) FARES", Dim, 12.sp)
        Choice(listOf("ON" to true, "OFF" to false), s.hiddenCity) { v -> set { it.copy(hiddenCity = v) } }

        Rule()
        T("DEAL = THIS FAR BELOW THE USUAL PRICE", Dim, 12.sp)
        Choice(listOf(20, 30, 40, 50).map { "$it%" to it }, s.margin) { n -> set { it.copy(margin = n) } }
        T("USUAL = THE MIDDLE PRICE THIS APP HAS SEEN FOR THAT ROUTE AND TIME OF YEAR. TAP DETAILS ON A ROUTE TO SEE IT OR SET YOUR OWN.", Dim, 12.sp)
        T("AUTOMATIC CHECK", Dim, 12.sp)
        Choice(listOf("OFF" to 0, "DAILY" to 24, "2X/DAY" to 12), s.everyHours) { n -> set { it.copy(everyHours = n) } }

        Rule()
        T("SCREEN COLOR", Dim, 12.sp)
        var hue by remember { mutableIntStateOf(s.hue) }
        var strength by remember { mutableIntStateOf(s.strength) }
        fun paint(h: Int, p: Int, save: Boolean) {
            hue = h; strength = p
            showColors(Settings(hue = h, strength = p))
            if (save) set { it.copy(hue = h, strength = p) }
        }
        Choice(listOf("GREEN" to (141 to 64), "AMBER" to (38 to 70), "BLUE" to (200 to 64), "WHITE" to (141 to 0)), hue to strength) { (h, p) -> paint(h, p, true) }
        Bar("Color", List(13) { Color.hsv(it * 30f % 360, 0.7f, 0.9f) }, hue / 359f, { paint((it * 359).roundToInt(), if (strength == 0) 64 else strength, false) }) { paint(hue, strength, true) }
        Bar("Strength", listOf(Color.White, Color.hsv(hue.toFloat(), 1f, 1f)), strength / 100f, { paint(hue, (it * 100).roundToInt(), false) }) { paint(hue, strength, true) }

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
