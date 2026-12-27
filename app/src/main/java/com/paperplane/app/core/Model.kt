package com.paperplane.app.core

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * A place to watch. Prices are in US dollars. [cap] always counts as a deal. [ownOneWay] and [ownReturn]
 * replace the usual price the app works out; they are separate because a return costs about twice as much.
 */
data class Destination(val code: String, val cap: Int? = null, val ownOneWay: Int? = null, val ownReturn: Int? = null) {
    fun own(s: Settings): Int? = if (s.roundTrip) ownReturn else ownOneWay
    fun withOwn(s: Settings, price: Int?) = if (s.roundTrip) copy(ownReturn = price) else copy(ownOneWay = price)
}

data class Settings(
    val home: String = "ORD",
    val destinations: List<Destination> = listOf("RIX", "ICN", "TYO", "SEA").map { Destination(it) },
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
    /** Percent below the usual price that counts as a deal. */
    val margin: Int = 30,
    /** Hours between automatic checks, 0 for never. */
    val everyHours: Int = 24,
    /** Screen color: a hue of 0 to 359, and a strength of 0 (white) to 100. */
    val hue: Int = 141,
    val strength: Int = 64,
) {
    val roundTrip get() = nightsMax > 0
    /** The middle of the range. Usual prices are tracked for this length. */
    val nights get() = (nightsMin + nightsMax) / 2
    val anyLength get() = nightsMax > nightsMin

    /** The calendar of quick prices cannot apply these, so they need live searches. */
    val filtered get() = maxStops < 2 || !hiddenCity

    /** Prices are only comparable within one of these. */
    fun historyKey(dest: String) = "$home-$dest-n$nights-s$maxStops-h${if (hiddenCity) 1 else 0}"

    /** Results shown on the board belong to one of these. */
    fun boardKey(dest: String) = "${historyKey(dest)}-$months-$from-$to" + if (anyLength) "-r$nightsMin-$nightsMax" else ""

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

/** What the board shows for one destination. */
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
)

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
)

object Json {
    fun write(s: AppState): String = JSONObject().apply {
        put("settings", JSONObject().apply {
            val c = s.settings
            put("home", c.home); put("months", c.months); put("from", c.from); put("to", c.to); put("nightsMin", c.nightsMin); put("nightsMax", c.nightsMax)
            put("hue", c.hue); put("strength", c.strength)
            put("maxStops", c.maxStops); put("hiddenCity", c.hiddenCity); put("margin", c.margin); put("everyHours", c.everyHours)
            put("destinations", JSONArray(c.destinations.map { d -> JSONObject().put("code", d.code).putOpt("cap", d.cap).putOpt("ownOneWay", d.ownOneWay).putOpt("ownReturn", d.ownReturn) }))
        })
        put("boards", JSONObject().apply { s.boards.forEach { (k, v) -> put(k, board(v)) } })
        put("log", JSONArray(s.log.map { JSONObject().put("at", it.at).put("text", it.text).put("deal", it.deal).putOpt("link", it.link) }))
        put("alerted", JSONObject().apply {
            s.alerted.forEach { (k, v) -> put(k, JSONArray(v.map { JSONObject().put("at", it.at).put("date", it.date).put("price", it.price) })) }
        })
        put("pausedUntil", s.pausedUntil)
    }.toString()

    fun read(text: String): AppState {
        val o = JSONObject(text)
        val c = o.getJSONObject("settings")
        val d = Settings()
        return AppState(
            settings = Settings(
                home = c.optString("home", d.home),
                destinations = c.getJSONArray("destinations").objects().map { Destination(it.getString("code"), it.int("cap"), it.int("ownOneWay"), it.int("ownReturn")) },
                months = c.optInt("months", d.months), from = c.optString("from"), to = c.optString("to"),
                
                // Version 1.0.0 had one fixed number of nights.
                nightsMin = c.optInt("nightsMin", c.optInt("nights", 0)), nightsMax = c.optInt("nightsMax", c.optInt("nights", 0)),
                hue = c.optInt("hue", d.hue), strength = c.optInt("strength", d.strength),
                maxStops = c.optInt("maxStops", d.maxStops),
                hiddenCity = c.optBoolean("hiddenCity", d.hiddenCity), margin = c.optInt("margin", d.margin),
                everyHours = c.optInt("everyHours", d.everyHours),
            ),
            boards = o.optJSONObject("boards").entries { getJSONObject(it).let(::board) },
            log = o.optJSONArray("log").objects().map { LogLine(it.getLong("at"), it.getString("text"), it.optBoolean("deal"), it.str("link")) },
            alerted = o.optJSONObject("alerted").entries { k ->
                getJSONArray(k).objects().map { Alerted(it.getLong("at"), it.getString("date"), it.getInt("price")) }
            },
            pausedUntil = o.optLong("pausedUntil"),
        )
    }

    private fun board(b: Board) = JSONObject().put("key", b.key).put("checkedAt", b.checkedAt).putOpt("usual", b.usual)
        .putOpt("error", b.error)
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
    )

    private fun <T> JSONObject?.entries(read: JSONObject.(String) -> T): Map<String, T> =
        this?.keys()?.asSequence()?.associateWith { read(it) } ?: emptyMap()
}

internal fun JSONArray?.objects(): List<JSONObject> = this?.let { a -> List(a.length()) { a.getJSONObject(it) } } ?: emptyList()
internal fun JSONObject.str(name: String): String? = if (isNull(name)) null else getString(name)
internal fun JSONObject.int(name: String): Int? = if (isNull(name)) null else getInt(name)
