package com.paperplane.app.core

import org.json.JSONObject
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** Prices from earlier checks of one route. */
data class History(
    /** Check day to (travel date to price), from the quick calendar. */
    val calendar: Map<LocalDate, Map<LocalDate, Int>> = emptyMap(),
    /** Check day to the cheapest live fare, used when filters are on. */
    val live: Map<LocalDate, Int> = emptyMap(),
) {
    /** Keeps the lowest price of the day when a route is checked more than once. */
    fun plus(today: LocalDate, prices: Map<LocalDate, Int>, best: Int?): History {
        val keep = today.minusDays(KEEP_DAYS)
        val merged = calendar[today].orEmpty().toMutableMap()
        prices.forEach { (d, p) -> merged[d] = minOf(p, merged[d] ?: p) }
        val lowest = listOfNotNull(best, live[today]).minOrNull()
        return History(
            (calendar + (today to merged)).filterKeys { it > keep },
            (if (lowest != null) live + (today to lowest) else live).filterKeys { it > keep },
        )
    }

    fun write(): String = JSONObject().apply {
        put("calendar", JSONObject().apply {
            calendar.forEach { (day, prices) -> put("$day", JSONObject().apply { prices.forEach { (d, p) -> put("$d", p) } }) }
        })
        put("live", JSONObject().apply { live.forEach { (d, p) -> put("$d", p) } })
    }.toString()

    companion object {
        const val KEEP_DAYS = 45L
        fun read(text: String): History {
            val o = JSONObject(text)
            fun prices(j: JSONObject) = j.keys().asSequence().associate { LocalDate.parse(it) to j.getInt(it) }
            val c = o.getJSONObject("calendar")
            return History(c.keys().asSequence().associate { LocalDate.parse(it) to prices(c.getJSONObject(it)) }, prices(o.getJSONObject("live")))
        }
    }
}

object Deals {
    /** Days either side of a travel date that count as the same season. */
    const val SEASON = 15L
    const val LIVE_DAYS_NEEDED = 5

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
    fun judge(s: Settings, d: Destination, b: Board?): Verdict {
        val own = d.own(s)
        val usual = own ?: b?.usual
        return Verdict(usual, own != null, b?.fare != null && isDeal(b.fare.price, usual, s.margin, d.cap))
    }

    fun median(v: List<Int>): Int? = if (v.isEmpty()) null else v.sorted().let { (it[(it.size - 1) / 2] + it[it.size / 2]) / 2 }

    fun isDeal(price: Int, usual: Int?, margin: Int, cap: Int?): Boolean =
        (cap != null && price <= cap) || (usual != null && price <= usual * (100 - margin) / 100.0)

    /** True unless this route already had an alert this week for the same travel month at about this price. */
    fun isNews(fare: Fare, before: List<Alerted>, now: Long): Boolean = before.none {
        now - it.at < 7 * 86_400_000L && it.date.take(7) == "${fare.date}".take(7) && fare.price > it.price * 0.95
    }
}

/**
 * Keeps us under Skiplagged's limit, which is around 10 requests a minute (seen 2026-12-26).
 * One route goes quickly; checking many takes longer.
 */
class Pace(private val clock: () -> Long, private val sleep: (Long) -> Unit) {
    private val sent = ArrayDeque<Long>()

    @Synchronized fun next() {
        val now = clock()
        while (sent.isNotEmpty() && now - sent.first() !in 0 until WINDOW) sent.removeFirst()
        val gap = sent.lastOrNull()?.let { it + GAP - now } ?: 0
        val full = if (sent.size >= MOST) sent.first() + WINDOW - now else 0
        maxOf(gap, full).let { if (it > 0) sleep(it) }
        sent += clock()
        while (sent.size > MOST) sent.removeFirst()
    }

    companion object { const val WINDOW = 61_000L; const val MOST = 8; const val GAP = 1_500L }
}

data class RouteResult(val board: Board, val history: History)

/** Checks one route: quick prices for the whole window, then live searches for the few dates that matter. */
class Checker(private val source: FareSource, private val sleep: (Long) -> Unit = Thread::sleep, private val pause: () -> Unit) {

    /** One spaced-out request. A short "busy" is waited out twice, anything longer ends the check. */
    private fun <T> ask(request: () -> T): T {
        for (wait in listOf(10L, 30L)) {
            pause()
            try { return request() } catch (e: SlowDownException) {
                if (e.seconds > 60) throw e
                sleep(maxOf(wait, e.seconds) * 1000)
            }
        }
        pause()
        return request()
    }

    fun check(s: Settings, dest: Destination, history: History, today: LocalDate, now: Long): RouteResult {
        val window = s.window(today) ?: throw SourceException("Travel dates are not valid. Fix them in CONFIG.")
        val prices = sortedMapOf<LocalDate, Int>()
        for (c in Deals.centers(window)) {
            prices += ask { source.calendar(s.home, dest.code, c, s.nights) }.filterKeys { it in window }
        }
        if (prices.isEmpty()) return RouteResult(Board(s.boardKey(dest.code), now, error = "No fares found for these dates"), history)

        val earlier = history.calendar.filterKeys { it < today }.values
        val typical = prices.mapValues { Deals.usual(it.key, prices, earlier) }
        val own = dest.own(s)
        val usual = typical.mapValues { own ?: it.value?.first }
        val earlierLive = history.live.filterKeys { it < today }.values.toList()

        val fares = trips(s, dest, prices, usual).mapNotNull { t ->
            ask { source.search(s.home, dest.code, t.leave, t.nights, s) }.firstOrNull()
        }
        // The calendar ignores filters, so its prices are too low to compare with. Once there are
        // enough filtered prices, those say what is usual instead.
        val typicalLive = if (s.filtered && earlierLive.size >= Deals.LIVE_DAYS_NEEDED) Deals.middle(earlierLive, earlierLive.size, true) else null
        fun typicalFor(f: Fare) = typicalLive ?: typical[f.date]
        fun deal(f: Fare) = Deals.isDeal(f.price, own ?: typicalFor(f)?.first, s.margin, dest.cap)

        val best = fares.filter(::deal).minByOrNull { it.price } ?: fares.minByOrNull { it.price }
        // While filtered prices are still being learned, only a fare that beats even the unfiltered ones has a usual price.
        val shown = best?.let { f -> typicalFor(f)?.takeIf { !s.filtered || typicalLive != null || Deals.isDeal(f.price, it.first, s.margin, null) } }
        val months = prices.entries.groupBy({ "${it.key}".take(7) }, { it.value }).map { it.key to it.value.min() }
        val board = Board(s.boardKey(dest.code), now, best, shown?.first, shown?.second, months, if (best == null) "No flights match your filters" else null)
        return RouteResult(board, history.plus(today, prices, if (s.filtered) fares.minOfOrNull { it.price } else null))
    }

    private data class Trip(val leave: LocalDate, val nights: Int, val price: Int)

    /** What to search live. With a range of nights, first finds the cheapest day to come back from the best departures. */
    private fun trips(s: Settings, dest: Destination, prices: Map<LocalDate, Int>, usual: Map<LocalDate, Int?>): List<Trip> {
        val days = datesToSearch(s, dest, prices, usual)
        if (!s.anyLength) return days.map { Trip(it, s.nights, prices.getValue(it)) }
        val found = days.map { leave ->
            ask { source.returns(s.home, dest.code, leave, s.nights) }
                .map { (back, price) -> Trip(leave, ChronoUnit.DAYS.between(leave, back).toInt(), price) }
                .filter { it.nights in s.nightsMin..s.nightsMax }
                .minWithOrNull(compareBy({ it.price }, { Math.abs(it.nights - s.nights) }))
                ?: Trip(leave, s.nights, prices.getValue(leave))
        }
        if (s.filtered) return found
        val cheapest = found.minBy { it.price }
        val drop = found.filter { Deals.isDeal(it.price, usual[it.leave], s.margin, dest.cap) }
            .minByOrNull { it.price.toDouble() / (usual[it.leave] ?: Int.MAX_VALUE) }
        return listOfNotNull(cheapest, drop).distinct()
    }

    private fun datesToSearch(s: Settings, dest: Destination, prices: Map<LocalDate, Int>, usual: Map<LocalDate, Int?>): List<LocalDate> {
        val byPrice = prices.entries.sortedWith(compareBy({ it.value }, { it.key })).map { it.key }
        val picked = mutableListOf(byPrice.first())
        // The biggest drop may be on a date that is not the cheapest one.
        prices.filter { (d, p) -> Deals.isDeal(p, usual[d], s.margin, dest.cap) }.keys
            .minByOrNull { prices.getValue(it).toDouble() / (usual[it] ?: Int.MAX_VALUE) }
            ?.let { if (it !in picked) picked += it }
        // With filters on, the cheapest dates may only be cheap for flights you don't want, and with a range
        // of nights another departure may have a cheaper way back. Look at a few more.
        val most = if (s.filtered) 4 else if (s.anyLength) 2 else 0   // 2 keeps a 6-month check within one minute of requests
        for (d in byPrice) {
            if (picked.size >= most) break
            if (picked.none { Math.abs(ChronoUnit.DAYS.between(it, d)) < 7 }) picked += d
        }
        return picked
    }
}
