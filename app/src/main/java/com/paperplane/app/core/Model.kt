package com.paperplane.app.core

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

/** A place to watch. [cap] is an optional price that always counts as a deal, in US dollars. */
data class Destination(val code: String, val cap: Int? = null)

data class Settings(
    val home: String = "ORD",
    val destinations: List<Destination> = listOf("RIX", "ICN", "TYO", "SEA").map { Destination(it) },
    /** Look this many months ahead, or between [from] and [to] when 0. */
    val months: Int = 6,
    val from: String = "",
    val to: String = "",
    /** Nights away for a round trip, 0 for one way. */
    val nights: Int = 0,
    /** Most stops: 0, 1 or 2 (any). */
    val maxStops: Int = 2,
    val hiddenCity: Boolean = true,
    /** Percent below the usual price that counts as a deal. */
    val margin: Int = 30,
    /** Hours between automatic checks, 0 for never. */
    val everyHours: Int = 24,
) {
    /** The calendar of quick prices cannot apply these, so they need live searches. */
    val filtered get() = maxStops < 2 || !hiddenCity

    /** Prices are only comparable within one of these. */
    fun historyKey(dest: String) = "$home-$dest-n$nights-s$maxStops-h${if (hiddenCity) 1 else 0}"

    /** Results shown on the board belong to one of these. */
    fun boardKey(dest: String) = "${historyKey(dest)}-$months-$from-$to"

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
) {
    val date: LocalDate get() = LocalDate.parse(departs.take(10))
}

/** What the board shows for one destination. */
data class Board(
    val key: String,
    val checkedAt: Long,
    val fare: Fare? = null,
    val usual: Int? = null,
    val deal: Boolean = false,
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
            put("home", c.home); put("months", c.months); put("from", c.from); put("to", c.to); put("nights", c.nights)
            put("maxStops", c.maxStops); put("hiddenCity", c.hiddenCity); put("margin", c.margin); put("everyHours", c.everyHours)
            put("destinations", JSONArray(c.destinations.map { d -> JSONObject().put("code", d.code).putOpt("cap", d.cap) }))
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
                destinations = c.getJSONArray("destinations").objects().map { Destination(it.getString("code"), it.int("cap")) },
                months = c.optInt("months", d.months), from = c.optString("from"), to = c.optString("to"),
                nights = c.optInt("nights", d.nights), maxStops = c.optInt("maxStops", d.maxStops),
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
        .put("deal", b.deal).putOpt("error", b.error)
        .put("months", JSONArray(b.months.map { JSONObject().put("m", it.first).put("p", it.second) }))
        .putOpt("fare", b.fare?.let { f ->
            JSONObject().put("price", f.price).put("airlines", f.airlines).put("from", f.fromAirport).put("to", f.toAirport)
                .put("departs", f.departs).put("arrives", f.arrives).put("duration", f.duration).put("stops", f.stops)
                .put("hidden", f.hiddenCity).put("separate", f.separateTickets).putOpt("returns", f.returns).put("link", f.link)
        })

    private fun board(o: JSONObject) = Board(
        o.getString("key"), o.getLong("checkedAt"),
        o.optJSONObject("fare")?.let { f ->
            Fare(f.getInt("price"), f.getString("airlines"), f.getString("from"), f.getString("to"), f.getString("departs"),
                f.getString("arrives"), f.getString("duration"), f.getInt("stops"), f.getBoolean("hidden"),
                f.getBoolean("separate"), f.str("returns"), f.getString("link"))
        },
        o.int("usual"), o.optBoolean("deal"), o.optJSONArray("months").objects().map { it.getString("m") to it.getInt("p") }, o.str("error"),
    )

    private fun <T> JSONObject?.entries(read: JSONObject.(String) -> T): Map<String, T> =
        this?.keys()?.asSequence()?.associateWith { read(it) } ?: emptyMap()
}

internal fun JSONArray?.objects(): List<JSONObject> = this?.let { a -> List(a.length()) { a.getJSONObject(it) } } ?: emptyList()
internal fun JSONObject.str(name: String): String? = if (isNull(name)) null else getString(name)
internal fun JSONObject.int(name: String): Int? = if (isNull(name)) null else getInt(name)
