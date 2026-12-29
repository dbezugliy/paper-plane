package com.paperplane.app

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.app.NotificationManager
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings as SystemSettings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalOverscrollConfiguration
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.paperplane.app.core.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDate
import kotlin.math.roundToInt

private val Bg = Color(0xFF050805)

/** [main] is exactly the picked color. Weaker shades only get darker, so the color itself never washes out. */
private class Shades(t: Tint) {
    val main = Color.hsv(t.hue.toFloat(), t.strength / 100f, 1f)
    val dim = darker(0.66f, 0.15f)
    val line = darker(0.42f, 0.05f)
    /** Dark enough to read any text on. */
    val fill = generateSequence(0.34f) { it - 0.02f }.map { lerp(Color.Black, main, it) }.first { it.luminance() < 0.035f }

    private fun darker(by: Float, least: Float): Color {
        var f = by
        while (f < 1f && lerp(Color.Black, main, f).luminance() < least) f += 0.02f
        return lerp(Color.Black, main, f.coerceAtMost(1f))
    }
}
/** Three colors, each with one job: [text] is every word, [lines] every border and divider, [alert] whatever needs a look. */
private class Colors(s: Settings) {
    val text = Shades(s.text)
    val lines = Shades(s.lines)
    val alert = Shades(s.alert)
}
private var colors by mutableStateOf(Colors(Settings()))
fun showColors(s: Settings) { colors = Colors(s) }

private val Ink get() = colors.text.main
private val Dim get() = colors.text.dim
private val Edge get() = colors.lines.main
private val Line get() = colors.lines.line
private val Alert get() = colors.alert.main

// ---- Pieces ----

@Composable
private fun T(text: String, color: Color = Ink, size: TextUnit = 14.sp, bold: Boolean = false, modifier: Modifier = Modifier, lines: Int = Int.MAX_VALUE) =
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

/** The label is always in the text color and the border in the lines color. A chosen or touched key is filled with a dark shade and gets a solid border. */
@Composable
private fun Key(text: String, modifier: Modifier = Modifier, on: Boolean = false, enabled: Boolean = true, quiet: Boolean = false, alert: Boolean = false, label: String = text, onClick: () -> Unit) {
    val touch = remember { MutableInteractionSource() }
    val pressed by touch.collectIsPressedAsState()
    val solid = on || pressed
    val lines = if (alert) colors.alert else colors.lines
    val words = if (alert) colors.alert else colors.text
    Box(
        modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).background(if (solid) lines.fill else Bg)
            .then(if (solid) Modifier.border(2.dp, lines.main) else Modifier.dashed(if (enabled && !quiet) lines.main else lines.line))
            .clickable(touch, null, enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label; selected = on }
            .padding(horizontal = 10.dp),
        Alignment.Center,
    ) { T(text, if (!enabled) words.line else if (quiet) words.dim else words.main, 13.sp, true, lines = 1) }
}

/** Runs only while a check does, and only while it is on screen. */
@Composable
private fun SonarScreen(code: String) {
    var step by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { withFrameMillis { }; delay(90); step++ } }
    val shades = colors.alert
    val seed = remember { (code + System.nanoTime()).hashCode() }
    val picture = remember(step, shades) {
        buildAnnotatedString {
            Sonar.frame(step, seed).forEachIndexed { r, row ->
                if (r > 0) append('\n')
                var i = 0
                while (i < row.size) {
                    val glow = row[i].glow
                    val from = i
                    while (i < row.size && row[i].glow == glow) i++
                    val shade = when (glow) { Sonar.Glow.BRIGHT -> shades.main; Sonar.Glow.TRAIL -> shades.dim; Sonar.Glow.FRAME -> shades.line }
                    withStyle(SpanStyle(shade)) { for (k in from until i) append(row[k].char) }
                }
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = "Checking $code" }, Alignment.Center) {
        // A monospace character is 0.6 as wide as the text is high. Fill the box, whatever the phone's font size is.
        val size = with(LocalDensity.current) { minOf(maxWidth / (Sonar.COLS * 0.605f), 15.dp).toSp() }
        BasicText(picture, style = TextStyle(fontSize = size, lineHeight = size * 1.2f, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold), softWrap = false)
    }
}

@Composable
private fun <V> Choice(options: List<Pair<String, V>>, value: V, onPick: (V) -> Unit) =
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp)) {
        options.forEach { (name, v) -> Key(name, Modifier.weight(1f), on = v == value) { onPick(v) } }
    }

/** Can be on or off by itself, unlike the keys of a [Choice]. */
@Composable
private fun Check(text: String, on: Boolean, modifier: Modifier, label: String, onChange: (Boolean) -> Unit) =
    Key("[${if (on) "X" else " "}] $text", modifier, on, label = label) { onChange(!on) }

@Composable
private fun Field(value: String, hint: String, modifier: Modifier = Modifier, number: Boolean = false, bad: Boolean = false, before: String = "", after: String = "", label: String = hint, onDone: () -> Unit = {}, onChange: (String) -> Unit) {
    val keyboard = LocalSoftwareKeyboardController.current
    BasicTextField(
        value, onChange, modifier.heightIn(min = 48.dp).dashed(if (bad) Alert else colors.lines.dim).padding(horizontal = 10.dp).semantics { contentDescription = label },
        textStyle = TextStyle(Ink, 14.sp, fontFamily = FontFamily.Monospace), singleLine = true, cursorBrush = SolidColor(Ink),
        keyboardOptions = KeyboardOptions(KeyboardCapitalization.Characters, false, if (number) KeyboardType.Number else KeyboardType.Text, ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { onDone(); keyboard?.hide() }),
        decorationBox = { inner -> Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            if (before.isNotEmpty()) T(before, Dim)
            Box(Modifier.weight(1f)) { if (value.isEmpty()) T(hint, Dim, lines = 1); inner() }
            if (after.isNotEmpty()) T(after, Dim)
        } },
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

private fun App.change(code: String, how: (Destination) -> Destination) = store.update { st ->
    st.copy(settings = st.settings.copy(destinations = st.settings.destinations.map { if (it.code == code) how(it) else it }))
}

/** The trip settings in one line, such as "6 MONTHS / RETURN 5-9 NIGHTS / NONSTOP". */
private fun summary(p: Plan, direction: String = "ONE WAY"): String = listOfNotNull(
    if (p.months == 0) p.window(LocalDate.now())?.let { "${it.start} TO ${it.endInclusive}" } ?: "DATES NOT VALID" else if (p.months == 12) "1 YEAR" else if (p.months == 1) "1 MONTH" else "${p.months} MONTHS",
    if (!p.roundTrip) direction else "RETURN ${if (p.anyLength) "${p.nightsMin}-${p.nightsMax}" else "${p.nights}"} NIGHTS",
    listOf("NONSTOP", "MAX 1 STOP", "ANY STOPS")[p.maxStops],
    "NO HIDDEN-CITY".takeIf { !p.hiddenCity },
).joinToString(" / ")

private fun Context.go(intent: Intent, app: App) = try { startActivity(intent) } catch (e: ActivityNotFoundException) { app.runner.message.value = "NO APP CAN OPEN THIS" }

/** Opens this app's own battery page, or its general page on phones without one. */
private fun Context.batterySettings(app: App) {
    val me = Uri.fromParts("package", packageName, null)
    try { startActivity(Intent("android.settings.VIEW_ADVANCED_POWER_USAGE_DETAIL", me)) }
    catch (e: Exception) { go(Intent(SystemSettings.ACTION_APPLICATION_DETAILS_SETTINGS, me), app) }
}

// ---- Screens ----

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Screen(app: App) = CompositionLocalProvider(LocalOverscrollConfiguration provides null) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val state by app.store.state.collectAsState()
    val message by app.runner.message.collectAsState()
    BackHandler(tab != 0) { tab = 0 }
    val idle = app.runner.progress.collectAsState().value == null
    // While the app is open, finish a paused check right on time. Otherwise the job does it, a little later.
    LifecycleResumeEffect(state.resume, state.pausedUntil, idle) {
        val wait = if (idle && state.resume.isNotEmpty()) app.scope.launch {
            delay((state.pausedUntil - System.currentTimeMillis()).coerceAtLeast(0) + 500)
            CheckService.start(app, state.resume)
        } else null
        onPauseOrDispose { wait?.cancel() }
    }
    Column(Modifier.fillMaxSize().background(Bg).safeDrawingPadding().padding(horizontal = 12.dp)) {
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            T("PAPER PLANE", size = 18.sp, bold = true)
            val hours = state.settings.everyHours
            Key(when (hours) { 0 -> "AUTO OFF"; 12 -> "AUTO 2X/DAY"; else -> "AUTO DAILY" }, quiet = hours == 0) {
                app.store.update { it.copy(settings = it.settings.copy(everyHours = when (hours) { 24 -> 12; 12 -> 0; else -> 24 })) }
                AutoCheckJob.schedule(app)
            }
        }
        Choice(listOf("BOARD" to 0, "LOG" to 1, "CONFIG" to 2), tab) { tab = it; app.runner.message.value = null }
        message?.let { T("! ${it.uppercase()}", Alert, 13.sp, modifier = Modifier.padding(top = 10.dp)) }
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
            // Several routes can take minutes, and the one being checked may be off the screen.
            if (p != null && p.total > 1) Key("STOP ALL", Modifier.fillMaxWidth()) { app.runner.stop() }
            else Key("CHECK ALL", Modifier.fillMaxWidth(), enabled = p == null && s.destinations.isNotEmpty()) { CheckService.start(context, s.routes.map { it.id }) }
        }
        if (s.destinations.isEmpty()) item { T("NO DESTINATIONS. ADD ONE IN CONFIG.", Dim) }
        items(s.routes, key = { it.id }) { r ->
            RouteCard(app, r, state.boards[r.id]?.takeIf { it.key == r.boardKey }, p, state.pausedUntil.takeIf { r.id in state.resume })
        }
    }
}

@Composable
private fun RouteCard(app: App, r: Route, b: Board?, p: Runner.Progress?, resumesAt: Long?) {
    val context = LocalContext.current
    val d = r.dest
    val name = "${r.from} to ${r.to}"
    var open by rememberSaveable(r.id) { mutableStateOf(false) }
    val f = b?.fare
    val q = b?.quick
    val v = Deals.judge(r, b)
    val tone = if (v.deal) Alert else Ink
    Column(Modifier.fillMaxWidth().dashed(if (v.deal) Alert else Line).padding(12.dp), Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                T("${r.from} > ${r.to}", tone, 18.sp, true, lines = 1)
                if (place(d.code).isNotEmpty()) T((if (r.homeward) "HOME FROM " else "") + place(d.code), Dim, 12.sp, lines = 1)
            }
            T(f?.let { "$${it.price}" } ?: q?.let { "~$${it.price}" } ?: "----", tone, 26.sp, true)
        }
        T(summary(d.plan), Dim, 12.sp)
        if (p?.id == r.id) {
            Rule()
            SonarScreen(name)
            T("SCANNING${if (p.total > 1) " ${p.index}/${p.total}" else ""}", Alert, 13.sp, true, Modifier.align(Alignment.CenterHorizontally))
            Rule()
            Key("STOP", Modifier.fillMaxWidth(), alert = true, label = "Stop checking") { app.runner.stop() }
            return@Column
        }
        if (f != null) {
            T("LEAVE ${moment(f.departs)}${f.returns?.let { "\nBACK  ${moment(it)}\n${f.nights} NIGHTS" } ?: ""}", tone, 13.sp)
            T(describe(f), Dim, 12.sp)
            T(f.airlines.uppercase() + (f.flights?.let { "\n$it" } ?: ""), Dim, 12.sp)
            T(when {
                v.deal && d.cap != null -> "*** DEAL ***  UNDER YOUR $${d.cap}"
                v.usual == null -> "USUAL PRICE: NOT KNOWN YET"
                else -> "${if (v.deal) "*** DEAL ***  " else ""}${if (v.own) "MY USUAL" else "USUAL"} $${v.usual}${off(f.price, v.usual)}"
            }, tone, 13.sp, v.deal)
            if (f.hiddenCity) T("GET OFF AT ${f.toAirport}${f.ticketTo?.let { ", TICKET GOES ON TO $it" } ?: ""}. CARRY-ON ONLY.", Dim, 12.sp)
        }
        if (f == null && q != null) {
            T("LEAVE ${shortDate("${q.date}")}${if (q.nights > 0) "\nBACK  ${shortDate("${q.date.plusDays(q.nights.toLong())}")}\n${q.nights} NIGHTS" else ""}", Ink, 13.sp)
            T("QUICK PRICE, NOT CONFIRMED YET${if (d.plan.filtered) ". IT MAY NOT FIT YOUR STOPS OR HIDDEN-CITY SETTING." else ""}", Dim, 12.sp)
        }
        b?.error?.let { T("! ${it.uppercase()}", Alert, 12.sp) }
        if (b?.partial == true) T("PARTIAL RESULT. ${if (resumesAt != null) "THE REST IS ON ITS WAY." else "CHECK AGAIN TO COMPLETE IT."}", Alert, 12.sp)
        if (resumesAt != null && p == null) Countdown(resumesAt)
        T(if (b == null || b.checkedAt == 0L) "NOT CHECKED WITH THESE SETTINGS" else "CHECKED ${stamp(b.checkedAt)}", Dim, 12.sp)
        if (open) {
            Rule()
            UsualPrice(app, r, b, v)
        }
        if (open && b != null && b.months.isNotEmpty()) {
            Rule()
            T("CHEAPEST PER MONTH${if (d.plan.roundTrip) ", ${d.plan.nights} NIGHTS" else ""}${if (d.plan.filtered) ", ANY FLIGHT" else ""}", Dim, 12.sp)
            val top = b.months.maxOf { it.second }
            b.months.forEach { (m, price) -> T("${monthName(m)}  ${"$$price".padEnd(6)} ${"#".repeat((price * 14 / top).coerceAtLeast(1))}", Ink, 13.sp, lines = 1) }
        }
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp)) {
            if (resumesAt != null && p == null) Key("CANCEL", Modifier.weight(1f), label = "Cancel $name") { app.runner.forget(r.id) }
            else Key(if (p != null && r.id in p.waiting) "WAITING" else "CHECK", Modifier.weight(1f), enabled = p == null, label = "Check $name") { CheckService.start(context, listOf(r.id)) }
            Key(if (open) "CLOSE" else "DETAILS", Modifier.weight(1f), label = "Details for $name") { open = !open }
        }
        if (f != null) {
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp)) {
                Key("SKIPLAGGED", Modifier.weight(1f), label = "Open $name on Skiplagged") { context.go(browse(f.link), app) }
                Key("GOOGLE", Modifier.weight(1f), label = "Open $name on Google Flights") { context.go(browse(googleFlights(r.from, r.to, f)), app) }
            }
            if (f.ticketTo == null && (f.hiddenCity || f.separateTickets)) T("GOOGLE MAY NOT SHOW THIS PRICE: ${if (f.hiddenCity) "IT IS A HIDDEN-CITY FARE" else "IT COMBINES SEPARATE TICKETS"}", Dim, 12.sp)
        }
    }
}

@Composable
private fun Countdown(at: Long) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(at) { while (now < at) { delay(1000 - System.currentTimeMillis() % 1000); now = System.currentTimeMillis() } }
    val left = ((at - now) / 1000).coerceAtLeast(0)
    T("WAITING FOR SKIPLAGGED. CONTINUES IN ${if (left >= 3600) "${left / 3600}H " else ""}${"%02d:%02d".format(left / 60 % 60, left % 60)}", Alert, 12.sp, true)
}

/** Says where the usual price comes from, and lets the user put in their own. */
@Composable
private fun UsualPrice(app: App, r: Route, b: Board?, v: Deals.Verdict) {
    val d = r.dest
    val trip = if (d.plan.roundTrip) "${d.plan.nights}-NIGHT RETURN" else "ONE WAY ${r.from} > ${r.to}"
    T("USUAL PRICE, $trip", Dim, 12.sp)
    val k = b?.basis
    val from = b?.fare?.date?.let { "${shortDate("${it.minusDays(Deals.SEASON)}").drop(4).substringBefore(",")} - ${shortDate("${it.plusDays(Deals.SEASON)}").drop(4).substringBefore(",")}" }
    T(when {
        k == null || b.usual == null -> "NOT KNOWN YET. RUN A CHECK."
        k.live -> "$${b.usual} IS THE MIDDLE OF ${k.count} PRICES FOR FLIGHTS THAT FIT YOUR SETTINGS, SPREAD OVER YOUR TRAVEL DATES, FROM ${if (k.days == 1) "1 DAY" else "${k.days} DAYS"} OF CHECKS. LOWEST $${k.low}, HIGHEST $${k.high}."
        else -> "$${b.usual} IS THE MIDDLE OF ${k.count} PRICES FOR LEAVING $from, FROM ${if (k.days == 1) "1 DAY" else "${k.days} DAYS"} OF CHECKS. LOWEST $${k.low}, HIGHEST $${k.high}."
    }, Ink, 12.sp)
    if (d.cap != null) T("DEAL AT $${d.cap} OR LESS, THE LIMIT YOU SET", Ink, 12.sp)
    else v.usual?.let { T("DEAL AT $${it * (100 - d.percent) / 100} OR LESS (${d.percent}% OFF $$it)", Ink, 12.sp) }
    var own by rememberSaveable(r.id, d.plan.roundTrip) { mutableStateOf(r.own?.toString() ?: "") }
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
        T("OR USE MY OWN:", Dim, 12.sp, modifier = Modifier.weight(1f))
        Field(own, "$ AUTO", Modifier.width(110.dp), number = true) { t ->
            own = t.filter(Char::isDigit).take(5)
            val n = own.toIntOrNull()?.takeIf { it > 0 }
            app.change(d.code) { r.copy(dest = it).withOwn(n) }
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
                T(l.text.uppercase(), if (l.deal) Alert else Ink, 12.sp, l.deal, Modifier.padding(start = 10.dp))
            }
        }
    }
}

@Composable
private fun ConfigTab(app: App, state: AppState) {
    val context = LocalContext.current
    val s = state.settings
    fun set(change: (Settings) -> Settings) = app.store.update { it.copy(settings = change(it.settings)) }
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
        T("ALERT ME AT % BELOW THE USUAL PRICE, OR AT A $ LIMIT INSTEAD", Dim, 12.sp)
        var editing by rememberSaveable { mutableStateOf<String?>(null) }
        s.destinations.forEach { d -> key(d.code) { DestinationRow(app, s.home, d, editing == d.code, s.destinations.size > 1) { editing = if (editing == d.code) null else d.code } } }
        var add by rememberSaveable { mutableStateOf("") }
        val addIt = {
            find(add) { c ->
                val now = app.store.state.value.settings
                when {
                    c == now.home -> app.runner.message.value = "$c IS YOUR HOME AIRPORT"
                    now.destinations.any { it.code == c } -> app.runner.message.value = "$c IS ALREADY ON THE LIST"
                    // Starts with the same trip settings as the last one, as those are the likeliest to fit.
                    else -> { set { it.copy(destinations = it.destinations + Destination(c, plan = it.destinations.lastOrNull()?.plan ?: Plan())) }; add = ""; editing = c }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Field(add, "ADD A CITY OR CODE", Modifier.weight(1f), onDone = addIt) { add = it }
            Key("ADD", label = "Add destination", onClick = addIt)
        }

        Rule()
        var painting by rememberSaveable { mutableStateOf(false) }
        Key(if (painting) "CLOSE COLORS" else "COLORS", Modifier.fillMaxWidth()) { painting = !painting }
        if (painting) ColorPicker(s) { t, l, a -> set { it.copy(text = t, lines = l, alert = a) } }

        Rule()
        T("PHONE SETTINGS. TAP TO CHANGE.", Dim, 12.sp)
        var tick by remember { mutableIntStateOf(0) }
        LifecycleResumeEffect(Unit) { tick++; onPauseOrDispose {} }
        val alerts = remember(tick) { context.getSystemService(NotificationManager::class.java).areNotificationsEnabled() }
        val free = remember(tick) { context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName) }
        Key("NOTIFICATIONS: ${if (alerts) "ON" else "OFF"}", Modifier.fillMaxWidth(), label = "Notifications") {
            context.go(Intent(SystemSettings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(SystemSettings.EXTRA_APP_PACKAGE, context.packageName), app)
        }
        if (!alerts) T("! DEALS CAN'T REACH YOU WHILE THIS IS OFF", Alert, 12.sp)
        Key("BATTERY: ${if (free) "UNRESTRICTED" else "LIMITED"}", Modifier.fillMaxWidth(), label = "Battery") { context.batterySettings(app) }
        if (!free) T("! CHECKS MAY RUN LATE. UNRESTRICTED IS BEST.", Alert, 12.sp)
        T("V${BuildConfig.VERSION_NAME} / FARES FROM SKIPLAGGED", Dim, 12.sp)
    }
}

/** One airport: its alert on the row itself, its trip settings behind EDIT. */
@Composable
private fun DestinationRow(app: App, home: String, d: Destination, open: Boolean, several: Boolean, onEdit: () -> Unit) {
    val p = d.plan
    fun plan(how: (Plan) -> Plan) { app.runner.message.value = null; app.change(d.code) { it.copy(plan = how(it.plan)) } }
    var percent by rememberSaveable { mutableStateOf("${d.percent}") }
    var cap by rememberSaveable { mutableStateOf(d.cap?.toString() ?: "") }
    Column(Modifier.fillMaxWidth().then(if (open) Modifier.dashed(Edge) else Modifier.dashed()).padding(10.dp), Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { T(d.code, bold = true, size = 16.sp); if (place(d.code).isNotEmpty()) T(place(d.code), Dim, 11.sp, lines = 1) }
            Field(if (d.cap != null) "" else percent, if (d.cap != null) "--" else "30", Modifier.width(62.dp), number = true, after = "%", label = "${d.code} percent below usual") { v ->
                // Typing a percentage switches back from a dollar limit.
                percent = v.filter(Char::isDigit).take(2); cap = ""
                app.change(d.code) { it.copy(percent = percent.toIntOrNull()?.takeIf { n -> n > 0 } ?: 30, cap = null) }
            }
            Field(cap, "--", Modifier.width(78.dp), number = true, before = "$", label = "${d.code} dollar limit") { v ->
                cap = v.filter(Char::isDigit).take(5)
                app.change(d.code) { it.copy(cap = cap.toIntOrNull()?.takeIf { n -> n > 0 }) }
            }
            Key(if (open) "CLOSE" else "EDIT", label = "Edit ${d.code}", onClick = onEdit)
        }
        T(summary(p, if (!p.back) "ONE WAY THERE" else if (!p.there) "ONE WAY HOME" else "ONE WAY THERE + ONE WAY HOME"), Dim, 11.sp)
        if (!open) return@Column

        Rule()
        T("TRAVEL WITHIN", Dim, 12.sp)
        Choice(listOf("1M" to 1, "3M" to 3, "6M" to 6, "1Y" to 12, "DATES" to 0), p.months) { m ->
            plan { c -> if (m == 0 && c.from.isEmpty()) c.copy(months = 0, from = "${LocalDate.now().plusDays(1)}", to = "${LocalDate.now().plusMonths(3)}") else c.copy(months = m) }
        }
        if (p.months == 0) {
            val bad = p.window(LocalDate.now()) == null
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Field(p.from, "FROM YYYY-MM-DD", Modifier.weight(1f), bad = bad) { v -> plan { it.copy(from = v.take(10)) } }
                Field(p.to, "TO YYYY-MM-DD", Modifier.weight(1f), bad = bad) { v -> plan { it.copy(to = v.take(10)) } }
            }
            if (bad) T("USE YYYY-MM-DD, WITH THE END AFTER THE START AND NOT IN THE PAST", Alert, 12.sp)
        }
        T("TRIP", Dim, 12.sp)
        Choice(listOf("ONE WAY" to false, "RETURN" to true), p.roundTrip) { r ->
            plan { if (!r) it.copy(nightsMin = 0, nightsMax = 0) else if (it.roundTrip) it else it.copy(nightsMin = 5, nightsMax = 9) }
        }
        if (!p.roundTrip) Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp)) {
            // At least one stays on: an airport with nothing to check would just vanish from the board.
            Check("$home > ${d.code}", p.there, Modifier.weight(1f), "One way to ${d.code}") { on -> if (p.back) plan { it.copy(there = on) } else app.runner.message.value = "PICK THE OTHER DIRECTION FIRST" }
            Check("${d.code} > $home", p.back, Modifier.weight(1f), "One way home from ${d.code}") { on -> if (p.there) plan { it.copy(back = on) } else app.runner.message.value = "PICK THE OTHER DIRECTION FIRST" }
        }
        if (p.there && p.back && !p.roundTrip) T("TWO SEPARATE SEARCHES. THE % OR $ ALERT APPLIES TO EACH FLIGHT.", Dim, 12.sp)
        if (p.roundTrip) Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(20.dp)) {
            Stepper("NIGHTS, AT LEAST", p.nightsMin, Modifier.weight(1f)) { n -> plan { it.copy(nightsMin = n, nightsMax = maxOf(n, it.nightsMax)) } }
            Stepper("NIGHTS, AT MOST", p.nightsMax, Modifier.weight(1f)) { n -> plan { it.copy(nightsMax = n, nightsMin = minOf(n, it.nightsMin)) } }
        }
        T("STOPS", Dim, 12.sp)
        Choice(listOf("NONSTOP" to 0, "MAX 1" to 1, "ANY" to 2), p.maxStops) { n -> plan { it.copy(maxStops = n) } }
        T("HIDDEN-CITY (SKIPLAGGED) FARES", Dim, 12.sp)
        Choice(listOf("ON" to true, "OFF" to false), p.hiddenCity) { v -> plan { it.copy(hiddenCity = v) } }
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp)) {
            if (several) Key("USE FOR ALL", Modifier.weight(1f), label = "Use ${d.code} trip settings for all") {
                app.store.update { st -> st.copy(settings = st.settings.copy(destinations = st.settings.destinations.map { it.copy(plan = p) })) }
                app.runner.message.value = "ALL AIRPORTS NOW USE THE ${d.code} TRIP SETTINGS"
            }
            Key("REMOVE", Modifier.weight(1f), label = "Remove ${d.code}") {
                app.store.update { st -> st.copy(settings = st.settings.copy(destinations = st.settings.destinations.filter { it.code != d.code })) }
            }
        }
    }
}

@Composable
private fun ColorPicker(s: Settings, save: (Tint, Tint, Tint) -> Unit) {
    var part by rememberSaveable { mutableIntStateOf(0) }
    var tints by remember { mutableStateOf(listOf(s.text, s.lines, s.alert)) }
    val now = tints[part]
    fun paint(t: Tint) {
        tints = tints.mapIndexed { i, old -> if (i == part) t else old }
        showColors(Settings(text = tints[0], lines = tints[1], alert = tints[2]))
    }
    val done = { save(tints[0], tints[1], tints[2]) }
    Choice(listOf("TEXT" to 0, "LINES" to 1, "ALERTS" to 2), part) { part = it }
    T(listOf("ALL WORDS, ON BUTTONS TOO", "ALL BORDERS AND DIVIDERS", "DEALS, CHECKS IN PROGRESS AND WARNINGS")[part], if (part == 2) Alert else Dim, 12.sp)
    Choice(listOf("GREEN" to Tint(), "AMBER" to AMBER, "RED" to Tint(0, 100), "BLUE" to Tint(200, 64), "WHITE" to Tint(141, 0)), now) { paint(it); done() }
    Bar("Color", List(13) { Color.hsv(it * 30f % 360, 1f, 1f) }, now.hue / 359f, { paint(Tint((it * 359).roundToInt(), if (now.strength == 0) 100 else now.strength)) }, done)
    Bar("Strength", listOf(Color.White, Color.hsv(now.hue.toFloat(), 1f, 1f)), now.strength / 100f, { paint(now.copy(strength = (it * 100).roundToInt())) }, done)
}
