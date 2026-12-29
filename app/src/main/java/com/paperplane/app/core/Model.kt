package com.paperplane.app.core

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** What kind of trip to look for. Every destination has its own. */
data class Plan(
    /** Look this many months ahead, or between [from] and [to] when 0. */
    val months: Int = 6,
    val from: String = "",
    val to: String = "",
    /** Fewest and most nights away for a round trip, both 0 for one way. */
    val nightsMin: Int = 0,
    val nightsMax: Int = 0,
    /** Most stops: 0, 1 or 2 (any). */
    val maxStops: Int = 2,
    val hiddenCity: Boolean = true,
    /** Which one-way flights to watch, each by itself. A return is always one trip there and back. */
    val there: Boolean = true,
    val back: Boolean = false,
) {
    val roundTrip get() = nightsMax > 0
    /** The middle of the range. Usual prices are tracked for this length. */
    val nights get() = (nightsMin + nightsMax) / 2
    val anyLength get() = nightsMax > nightsMin
    /** The calendar of quick prices cannot apply these, so they need live searches. */
    val filtered get() = maxStops < 2 || !hiddenCity

    /** The travel dates to search, or null when the typed dates make no sense. */
    fun window(today: LocalDate): ClosedRange<LocalDate>? {
        val tomorrow = today.plusDays(1)
        val last = today.plusDays(330)   // airlines sell about 11 months ahead
        if (months > 0) return tomorrow..minOf(today.plusMonths(months.toLong()), last)
        val a = parseDate(from) ?: return null
        val b = parseDate(to) ?: return null
        val start = maxOf(a, tomorrow)
        val end = minOf(b, last)
        return if (start <= end) start..end else null
    }
}

/**
 * A place to watch. Prices are in US dollars. A fare is a deal at [cap] or less if that is set, otherwise
 * at [percent] below the usual price. [ownOneWay], [ownBack] (one way home) and [ownReturn] replace the usual
 * price the app works out; they are separate because each kind of trip has its own price.
 */
data class Destination(
    val code: String,
    val percent: Int = 30,
    val cap: Int? = null,
    val ownOneWay: Int? = null,
    val ownReturn: Int? = null,
    val ownBack: Int? = null,
    val plan: Plan = Plan(),
) {
    /** What to check for this place: one trip, or a one-way flight in either or both directions. */
    fun routes(home: String): List<Route> =
        if (plan.roundTrip || !plan.back) listOf(Route(home, this))
        else listOfNotNull(Route(home, this).takeIf { plan.there }, Route(home, this, homeward = true))
}

/** One thing to check, with its own box on the board. [homeward] is a one-way flight back to [home]. */
data class Route(val home: String, val dest: Destination, val homeward: Boolean = false) {
    val plan get() = dest.plan
    val from get() = if (homeward) dest.code else home
    val to get() = if (homeward) home else dest.code
    /** Results, alerts and waiting checks are stored under this. */
    val id get() = if (homeward) "${dest.code}-HOME" else dest.code

    val own: Int? get() = if (plan.roundTrip) dest.ownReturn else if (homeward) dest.ownBack else dest.ownOneWay
    fun withOwn(price: Int?): Destination =
        if (plan.roundTrip) dest.copy(ownReturn = price) else if (homeward) dest.copy(ownBack = price) else dest.copy(ownOneWay = price)

    /** Prices are only comparable within one of these. */
    val historyKey get() = "$from-$to-n${plan.nights}-s${plan.maxStops}-h${if (plan.hiddenCity) 1 else 0}"

    /** Results shown on the board belong to one of these. */
    val boardKey get() = "$historyKey-${plan.months}-${plan.from}-${plan.to}" +
        if (plan.anyLength) "-r${plan.nightsMin}-${plan.nightsMax}" else ""
}

/** A hue of 0 to 359, and a strength of 0 (white) to 100. */
data class Tint(val hue: Int = 141, val strength: Int = 64)

val AMBER = Tint(38, 70)

data class Settings(
    val home: String = "ORD",
    val destinations: List<Destination> = listOf("RIX", "ICN", "TYO", "SEA").map { Destination(it) },
    /** Hours between automatic checks, 0 for never. */
    val everyHours: Int = 24,
    val text: Tint = Tint(),
    val lines: Tint = Tint(),
    /** Deals, running checks and warnings. */
    val alert: Tint = AMBER,
) {
    val routes: List<Route> get() = destinations.flatMap { it.routes(home) }
}

fun parseDate(s: String): LocalDate? = try { LocalDate.parse(s.trim()) } catch (e: Exception) { null }

data class Fare(
    val price: Int,
    val airlines: String,
    val fromAirport: String,
    val toAirport: String,
    /** Local airport times, as "2027-02-08T13:05". */
    val departs: String,
    val arrives: String,
    val duration: String,
    val stops: Int,
    val hiddenCity: Boolean,
    val separateTickets: Boolean,
    val returns: String?,
    val link: String,
    /** Flight numbers, as "UA 881" or "F9 3171, F9 605". */
    val flights: String? = null,
    /** Where a hidden-city ticket really ends, if known. */
    val ticketTo: String? = null,
) {
    val date: LocalDate get() = LocalDate.parse(departs.take(10))
    val nights: Int? get() = returns?.let { ChronoUnit.DAYS.between(date, LocalDate.parse(it.take(10))).toInt() }
}

/** The prices behind a usual price. */
data class Basis(val low: Int, val high: Int, val count: Int, val days: Int, val live: Boolean)

/** A price from the calendar that no live search has confirmed. */
data class Quick(val price: Int, val date: LocalDate, val nights: Int)

/** What the board shows for one route. */
data class Board(
    val key: String,
    val checkedAt: Long,
    val fare: Fare? = null,
    /** The usual price the app worked out. The user's own may replace it: see [Deals.judge]. */
    val usual: Int? = null,
    val basis: Basis? = null,
    /** Cheapest quick price per travel month, "2027-02" to dollars. */
    val months: List<Pair<String, Int>> = emptyList(),
    val error: String? = null,
    /** The check was cut short. What it found so far still counts. */
    val partial: Boolean = false,
    /** Shown when a check was cut short before any live search. */
    val quick: Quick? = null,
) {
    /** Fills the gaps of a check that was cut short with what [old] knew. */
    fun over(old: Board?): Board {
        if (!partial || old == null || old.key != key) return this
        val both = copy(months = (old.months.toMap() + months.toMap()).toList().sortedBy { it.first })
        if (fare != null || old.fare == null) return both
        return both.copy(checkedAt = old.checkedAt, fare = old.fare, usual = old.usual, basis = old.basis, quick = null)
    }
}

data class LogLine(val at: Long, val text: String, val deal: Boolean = false, val link: String? = null)

/** The last alert sent for a route, so the same fare does not alert every day. */
data class Alerted(val at: Long, val date: String, val price: Int)

data class AppState(
    val settings: Settings = Settings(),
    val boards: Map<String, Board> = emptyMap(),
    val log: List<LogLine> = emptyList(),
    val alerted: Map<String, List<Alerted>> = emptyMap(),
    /** No requests before this time: Skiplagged asked us to wait. */
    val pausedUntil: Long = 0,
    /** Routes to finish once the pause is over. */
    val resume: List<String> = emptyList(),
    /** Pauses in a row without finishing a route. Each one makes the next wait longer. */
    val strikes: Int = 0,
)

object Json {
    fun write(s: AppState): String = JSONObject().apply {
        put("settings", JSONObject().apply {
            val c = s.settings
            put("home", c.home); put("everyHours", c.everyHours); put("text", tint(c.text)); put("lines", tint(c.lines)); put("alert", tint(c.alert))
            put("destinations", JSONArray(c.destinations.map { d ->
                plan(d.plan).put("code", d.code).put("percent", d.percent)
                    .putOpt("cap", d.cap).putOpt("ownOneWay", d.ownOneWay).putOpt("ownReturn", d.ownReturn).putOpt("ownBack", d.ownBack)
            }))
        })
        put("boards", JSONObject().apply { s.boards.forEach { (k, v) -> put(k, board(v)) } })
        put("log", JSONArray(s.log.map { JSONObject().put("at", it.at).put("text", it.text).put("deal", it.deal).putOpt("link", it.link) }))
        put("alerted", JSONObject().apply {
            s.alerted.forEach { (k, v) -> put(k, JSONArray(v.map { JSONObject().put("at", it.at).put("date", it.date).put("price", it.price) })) }
        })
        put("pausedUntil", s.pausedUntil); put("resume", JSONArray(s.resume)); put("strikes", s.strikes)
    }.toString()

    fun read(text: String): AppState {
        val o = JSONObject(text)
        val c = o.getJSONObject("settings")
        // Up to version 1.1.0 there was one plan and one color for everything.
        val shared = plan(c, Plan())
        val color = Tint(c.optInt("hue", 141), c.optInt("strength", 64))
        val text = c.optJSONObject("text")?.let(::tint) ?: color
        // Up to version 1.2.0 alerts were amber, or blue next to orange text.
        val alert = if (text.hue in 20..65 && text.strength > 25) Tint(195, 64) else AMBER
        return AppState(
            settings = Settings(
                home = c.optString("home", "ORD"),
                destinations = c.getJSONArray("destinations").objects().map {
                    Destination(it.getString("code"), it.optInt("percent", 30), it.int("cap"), it.int("ownOneWay"), it.int("ownReturn"), it.int("ownBack"), plan(it, shared))
                },
                everyHours = c.optInt("everyHours", 24),
                text = text, lines = c.optJSONObject("lines")?.let(::tint) ?: color, alert = c.optJSONObject("alert")?.let(::tint) ?: alert,
            ),
            boards = o.optJSONObject("boards").entries { getJSONObject(it).let(::board) },
            log = o.optJSONArray("log").objects().map { LogLine(it.getLong("at"), it.getString("text"), it.optBoolean("deal"), it.str("link")) },
            alerted = o.optJSONObject("alerted").entries { k ->
                getJSONArray(k).objects().map { Alerted(it.getLong("at"), it.getString("date"), it.getInt("price")) }
            },
            pausedUntil = o.optLong("pausedUntil"),
            resume = o.optJSONArray("resume")?.let { a -> List(a.length()) { a.getString(it) } } ?: emptyList(),
            strikes = o.optInt("strikes"),
        )
    }

    private fun tint(t: Tint) = JSONObject().put("hue", t.hue).put("strength", t.strength)
    private fun tint(o: JSONObject) = Tint(o.getInt("hue"), o.getInt("strength"))

    private fun plan(p: Plan) = JSONObject().put("months", p.months).put("from", p.from).put("to", p.to)
        .put("nightsMin", p.nightsMin).put("nightsMax", p.nightsMax).put("maxStops", p.maxStops).put("hiddenCity", p.hiddenCity)
        .put("there", p.there).put("back", p.back)

    private fun plan(o: JSONObject, d: Plan) = Plan(
        o.optInt("months", d.months), o.optString("from", d.from), o.optString("to", d.to),
        // Version 1.0.0 had one fixed number of nights.
        o.optInt("nightsMin", o.optInt("nights", d.nightsMin)), o.optInt("nightsMax", o.optInt("nights", d.nightsMax)),
        o.optInt("maxStops", d.maxStops), o.optBoolean("hiddenCity", d.hiddenCity),
        o.optBoolean("there", d.there), o.optBoolean("back", d.back),
    )

    private fun board(b: Board) = JSONObject().put("key", b.key).put("checkedAt", b.checkedAt).putOpt("usual", b.usual)
        .putOpt("error", b.error).put("partial", b.partial)
        .putOpt("quick", b.quick?.let { JSONObject().put("price", it.price).put("date", "${it.date}").put("nights", it.nights) })
        .putOpt("basis", b.basis?.let { JSONObject().put("low", it.low).put("high", it.high).put("count", it.count).put("days", it.days).put("live", it.live) })
        .put("months", JSONArray(b.months.map { JSONObject().put("m", it.first).put("p", it.second) }))
        .putOpt("fare", b.fare?.let { f ->
            JSONObject().put("price", f.price).put("airlines", f.airlines).put("from", f.fromAirport).put("to", f.toAirport)
                .put("departs", f.departs).put("arrives", f.arrives).put("duration", f.duration).put("stops", f.stops)
                .put("hidden", f.hiddenCity).put("separate", f.separateTickets).putOpt("returns", f.returns).put("link", f.link)
                .putOpt("flights", f.flights).putOpt("ticketTo", f.ticketTo)
        })

    private fun board(o: JSONObject) = Board(
        o.getString("key"), o.getLong("checkedAt"),
        o.optJSONObject("fare")?.let { f ->
            Fare(f.getInt("price"), f.getString("airlines"), f.getString("from"), f.getString("to"), f.getString("departs"),
                f.getString("arrives"), f.getString("duration"), f.getInt("stops"), f.getBoolean("hidden"),
                f.getBoolean("separate"), f.str("returns"), f.getString("link"), f.str("flights"), f.str("ticketTo"))
        },
        o.int("usual"), o.optJSONObject("basis")?.let { Basis(it.getInt("low"), it.getInt("high"), it.getInt("count"), it.getInt("days"), it.getBoolean("live")) },
        o.optJSONArray("months").objects().map { it.getString("m") to it.getInt("p") }, o.str("error"),
        o.optBoolean("partial"), o.optJSONObject("quick")?.let { Quick(it.getInt("price"), LocalDate.parse(it.getString("date")), it.getInt("nights")) },
    )

    private fun <T> JSONObject?.entries(read: JSONObject.(String) -> T): Map<String, T> =
        this?.keys()?.asSequence()?.associateWith { read(it) } ?: emptyMap()
}

internal fun JSONArray?.objects(): List<JSONObject> = this?.let { a -> List(a.length()) { a.getJSONObject(it) } } ?: emptyList()
internal fun JSONObject.str(name: String): String? = if (isNull(name)) null else getString(name)
internal fun JSONObject.int(name: String): Int? = if (isNull(name)) null else getInt(name)
