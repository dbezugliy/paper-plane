package com.paperplane.app.core

import org.json.JSONObject
import java.io.IOException
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** Prices from earlier checks of one route. */
data class History(
    /** Check day to (travel date to price), from the quick calendar. */
    val calendar: Map<LocalDate, Map<LocalDate, Int>> = emptyMap(),
    /** The same from live searches on dates spread over the window, used when filters are on. */
    val live: Map<LocalDate, Map<LocalDate, Int>> = emptyMap(),
) {
    /** Keeps the lowest price of the day when a route is checked more than once. */
    fun plus(today: LocalDate, prices: Map<LocalDate, Int>, samples: Map<LocalDate, Int> = emptyMap()): History {
        fun Map<LocalDate, Map<LocalDate, Int>>.add(new: Map<LocalDate, Int>): Map<LocalDate, Map<LocalDate, Int>> {
            val merged = this[today].orEmpty().toMutableMap()
            new.forEach { (d, p) -> merged[d] = minOf(p, merged[d] ?: p) }
            return (if (merged.isEmpty()) this else this + (today to merged)).filterKeys { it > today.minusDays(KEEP_DAYS) }
        }
        return History(calendar.add(prices), live.add(samples))
    }

    fun write(): String = JSONObject().apply {
        for ((name, checks) in listOf("calendar" to calendar, "samples" to live)) put(name, JSONObject().apply {
            checks.forEach { (day, prices) -> put("$day", JSONObject().apply { prices.forEach { (d, p) -> put("$d", p) } }) }
        })
    }.toString()

    companion object {
        const val KEEP_DAYS = 45L
        fun read(text: String): History {
            val o = JSONObject(text)
            fun prices(j: JSONObject) = j.keys().asSequence().associate { LocalDate.parse(it) to j.getInt(it) }
            fun checks(j: JSONObject?) = j?.keys()?.asSequence()?.associate { LocalDate.parse(it) to prices(j.getJSONObject(it)) } ?: emptyMap()
            return History(checks(o.optJSONObject("calendar")), checks(o.optJSONObject("samples")))
        }
    }
}

object Deals {
    /** Days either side of a travel date that count as the same season. */
    const val SEASON = 15L
    /** Fewer live prices than this say nothing about what is usual. */
    const val SAMPLES_NEEDED = 2

    /** Dates to ask the calendar about, so that its 60-day views cover the window. */
    fun centers(window: ClosedRange<LocalDate>): List<LocalDate> =
        generateSequence(window.start.plusDays(29)) { it.plusDays(59) }.takeWhile { it.minusDays(29) <= window.endInclusive }.toList()

    /**
     * What a flight around [date] usually costs: the middle price for that time of year in earlier checks,
     * or in today's prices until there are any. Comparing within a season keeps a cheap February from
     * looking like a deal just because July is expensive.
     */
    fun usual(date: LocalDate, today: Map<LocalDate, Int>, earlier: Collection<Map<LocalDate, Int>>): Pair<Int, Basis>? {
        fun near(m: Map<LocalDate, Int>) = m.filterKeys { Math.abs(ChronoUnit.DAYS.between(date, it)) <= SEASON }.values
        val past = earlier.map(::near).filter { it.isNotEmpty() }
        return middle(past.flatten().ifEmpty { near(today).toList() }, maxOf(past.size, 1), false)
    }

    fun middle(prices: List<Int>, days: Int, live: Boolean): Pair<Int, Basis>? =
        median(prices)?.let { it to Basis(prices.min(), prices.max(), prices.size, days, live) }

    data class Verdict(val usual: Int?, val own: Boolean, val deal: Boolean)

    /** Judges the fare on the board by the settings as they are now. */
    fun judge(r: Route, b: Board?): Verdict {
        val usual = r.own ?: b?.usual
        return Verdict(usual, r.own != null, b?.fare != null && isDeal(b.fare.price, usual, r.dest))
    }

    fun median(v: List<Int>): Int? = if (v.isEmpty()) null else v.sorted().let { (it[(it.size - 1) / 2] + it[it.size / 2]) / 2 }

    /** A dollar limit replaces the percentage. */
    fun isDeal(price: Int, usual: Int?, d: Destination): Boolean =
        if (d.cap != null) price <= d.cap else usual != null && price <= usual * (100 - d.percent) / 100.0

    /** True unless this route already had an alert this week for the same travel month at about this price. */
    fun isNews(fare: Fare, before: List<Alerted>, now: Long): Boolean = before.none {
        now - it.at < 7 * 86_400_000L && it.date.take(7) == "${fare.date}".take(7) && fare.price > it.price * 0.95
    }
}

/**
 * Keeps us under Skiplagged's limits. It allows around 10 requests a minute (seen 2026-12-26) and an unpublished
 * number an hour. [sent] holds the times of earlier requests, and [save] keeps them for when the app restarts.
 */
class Pace(private val clock: () -> Long, private val sleep: (Long) -> Unit, sent: List<Long> = emptyList(), private val save: (List<Long>) -> Unit = {}) {
    private val sent = ArrayDeque(sent)

    @Synchronized fun next() {
        val now = clock()
        while (sent.isNotEmpty() && now - sent.first() !in 0 until HOUR) sent.removeFirst()
        // Wait until there is room for a good part of a route, not just for one request.
        if (sent.size >= HOURLY) throw SlowDownException((sent[sent.size - HOURLY + ROOM - 1] + HOUR - now) / 1000 + 1, "Staying under the hourly limit", own = true)
        val gap = sent.lastOrNull()?.let { it + GAP - now } ?: 0
        val full = if (sent.size >= MOST) sent[sent.size - MOST] + WINDOW - now else 0
        maxOf(gap, full).let { if (it > 0) sleep(it) }
        sent += clock()
        save(sent.toList())
    }

    companion object {
        const val WINDOW = 61_000L; const val MOST = 8; const val GAP = 1_500L
        const val HOUR = 3_600_000L; const val HOURLY = 40; const val ROOM = 12
    }
}

/** [stopped] says why the check was cut short. The board and history then hold what it found until then. */
data class RouteResult(val board: Board, val history: History, val stopped: Exception? = null)

/** Checks one route: quick prices for the whole window, then live searches for the few dates that matter. */
class Checker(private val source: FareSource, private val sleep: (Long) -> Unit = Thread::sleep) {
    private var stopped: Exception? = null

    /** One request, or null once the check has been cut short. "Busy for a few seconds" is waited out. */
    private fun <T> ask(request: () -> T): T? {
        if (stopped != null) return null
        for (attempt in 1..TRIES) {
            try { return request() } catch (e: SlowDownException) {
                if (e.seconds > 60) { stopped = e; return null }
                if (attempt < TRIES) sleep(maxOf(e.seconds + 1, attempt * 3L) * 1000)
            } catch (e: IOException) { stopped = e; return null }
        }
        stopped = SlowDownException(120, "Skiplagged is busy")
        return null
    }

    fun check(route: Route, history: History, today: LocalDate, now: Long): RouteResult {
        val dest = route.dest
        val plan = route.plan
        val key = route.boardKey
        val window = plan.window(today) ?: throw SourceException("Travel dates are not valid. Fix them in CONFIG.")
        val prices = sortedMapOf<LocalDate, Int>()
        for (c in Deals.centers(window)) {
            prices += ask { source.calendar(route.from, route.to, c, plan.nights) }.orEmpty().filterKeys { it in window }
        }
        if (prices.isEmpty()) stopped?.let { throw it }
        if (prices.isEmpty()) return RouteResult(Board(key, now, error = "No fares found for these dates"), history)

        val earlier = history.calendar.filterKeys { it < today }.values
        val typical = prices.mapValues { Deals.usual(it.key, prices, earlier) }
        fun search(t: Trip) = ask { source.search(route.from, route.to, t.leave, t.nights, plan) }?.firstOrNull()
        val trips = trips(route, prices, typical.mapValues { route.own ?: it.value?.first })
        val fares = trips.mapNotNull(::search).toMutableList()

        // The calendar ignores filters, so its prices are too low to compare with. Instead, look up matching
        // flights on dates spread over the window: enough on the first check, then one more each time.
        var samples = emptyMap<LocalDate, Int>()
        var typicalLive: Pair<Int, Basis>? = null
        if (plan.filtered) {
            val seen = history.live.values.sumOf { it.size }
            val sampled = spread(prices.keys.toList(), if (seen < 6) 3 else 1, today).mapNotNull { search(Trip(it, plan.nights, 0)) }
            samples = sampled.associate { it.date to it.price }
            fares += sampled
            val all = history.live + (today to history.live[today].orEmpty() + samples)
            val known = all.values.flatMap { it.values }
            if (known.size >= Deals.SAMPLES_NEEDED) typicalLive = Deals.middle(known, all.values.count { it.isNotEmpty() }, true)
        }
        fun typicalFor(f: Fare) = if (plan.filtered) typicalLive else typical[f.date]
        fun deal(f: Fare) = Deals.isDeal(f.price, route.own ?: typicalFor(f)?.first, dest)

        val best = fares.filter(::deal).minByOrNull { it.price } ?: fares.minByOrNull { it.price }
        val quick = if (best == null && stopped != null) trips.minBy { it.price }.let { Quick(it.price, it.leave, it.nights) } else null
        val shown = if (best != null) typicalFor(best) else if (plan.filtered) null else quick?.let { typical[it.date] }
        val months = prices.entries.groupBy({ "${it.key}".take(7) }, { it.value }).map { it.key to it.value.min() }
        val board = Board(key, now, best, shown?.first, shown?.second, months, if (best == null && stopped == null) "No flights match your settings" else null, stopped != null, quick)
        return RouteResult(board, history.plus(today, prices, samples), stopped)
    }

    /** [n] dates spread evenly, shifted from day to day so that later checks look at other dates. */
    private fun spread(days: List<LocalDate>, n: Int, today: LocalDate): List<LocalDate> {
        val shift = (today.toEpochDay() * 0.618) % 1.0
        return List(n) { days[(((it + shift) / n) * days.size).toInt().coerceIn(days.indices)] }.distinct()
    }

    private data class Trip(val leave: LocalDate, val nights: Int, val price: Int)

    /** What to search live. With a range of nights, first finds the cheapest day to come back from the best departures. */
    private fun trips(route: Route, prices: Map<LocalDate, Int>, usual: Map<LocalDate, Int?>): List<Trip> {
        val dest = route.dest
        val plan = route.plan
        val days = datesToSearch(dest, prices, usual)
        if (!plan.anyLength) return days.map { Trip(it, plan.nights, prices.getValue(it)) }
        val found = days.mapNotNull { leave ->
            ask { source.returns(route.from, route.to, leave, plan.nights) }
                ?.map { (back, price) -> Trip(leave, ChronoUnit.DAYS.between(leave, back).toInt(), price) }
                ?.filter { it.nights in plan.nightsMin..plan.nightsMax }
                ?.let { stays -> stays.minWithOrNull(compareBy({ it.price }, { Math.abs(it.nights - plan.nights) })) ?: Trip(leave, plan.nights, prices.getValue(leave)) }
        }.ifEmpty { listOf(Trip(days[0], plan.nights, prices.getValue(days[0]))) }
        if (plan.filtered) return found
        val cheapest = found.minBy { it.price }
        val drop = found.filter { Deals.isDeal(it.price, usual[it.leave], dest) }
            .minByOrNull { it.price.toDouble() / (usual[it.leave] ?: Int.MAX_VALUE) }
        return listOfNotNull(cheapest, drop).distinct()
    }

    private fun datesToSearch(dest: Destination, prices: Map<LocalDate, Int>, usual: Map<LocalDate, Int?>): List<LocalDate> {
        val byPrice = prices.entries.sortedWith(compareBy({ it.value }, { it.key })).map { it.key }
        val picked = mutableListOf(byPrice.first())
        // The biggest drop may be on a date that is not the cheapest one.
        prices.filter { (d, p) -> Deals.isDeal(p, usual[d], dest) }.keys
            .minByOrNull { prices.getValue(it).toDouble() / (usual[it] ?: Int.MAX_VALUE) }
            ?.let { if (it !in picked) picked += it }
        // With filters on, the cheapest date may only be cheap for flights you don't want, and with a range
        // of nights another departure may have a cheaper way back. Look at one more.
        if (dest.plan.filtered || dest.plan.anyLength) for (d in byPrice) {
            if (picked.size >= 2) break
            if (picked.none { Math.abs(ChronoUnit.DAYS.between(it, d)) < 7 }) picked += d
        }
        return picked
    }

    private companion object { const val TRIES = 6 }
}
