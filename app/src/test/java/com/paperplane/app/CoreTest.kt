package com.paperplane.app

import com.paperplane.app.core.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.time.LocalDate

/** The .txt files are real answers from Skiplagged, recorded 2026-12-26. */
class CoreTest {
    private val today = LocalDate.parse("2026-12-26")
    private fun recorded(name: String) = javaClass.getResource("/$name.txt")!!.readText()
    private fun day(s: String) = LocalDate.parse(s)

    @Test fun readsTheCalendar() {
        val c = Skiplagged { recorded("calendar") }.calendar("ORD", "TYO", day("2027-03-10"), 0)
        assertEquals(60, c.size)
        assertEquals(448, c[day("2027-02-08")])
    }

    @Test fun roundTripsAskForAReturnDate() {
        var sent = ""
        val c = Skiplagged { sent = it; recorded("calendar_roundtrip") }.calendar("ORD", "TYO", day("2027-03-10"), 14)
        assertEquals("2027-03-24", JSONObject(sent).getJSONObject("params").getJSONObject("arguments").getString("returnDate"))
        assertEquals(941, c[day("2027-02-08")])
    }

    @Test fun readsLiveFares() {
        val f = Skiplagged { recorded("search") }.search("ORD", "TYO", day("2027-02-08"), 0, Settings())
        assertEquals(listOf(448, 448, 451), f.map { it.price })
        assertTrue(f[0].hiddenCity)
        assertEquals(0, f[0].stops)
        assertEquals("HND", f[0].toAirport)
        assertEquals("2027-02-08T13:05", f[0].departs)
        assertTrue(f[0].link.startsWith("https://skiplagged.com/flights/"))
    }

    @Test fun roundTripsAlwaysShowWhenYouReturn() =
        assertEquals("2027-02-22", Skiplagged { recorded("search") }.search("ORD", "TYO", day("2027-02-08"), 14, Settings())[0].returns)

    @Test fun hiddenCityFaresAreDroppedWhenOff() =
        assertTrue(Skiplagged { recorded("search") }.search("ORD", "TYO", day("2027-02-08"), 0, Settings(hiddenCity = false)).isEmpty())

    @Test fun resolvesNamesAndReportsErrors() {
        assertEquals("RIX", Skiplagged { recorded("iata") }.resolve("Riga"))
        val e = assertThrows(SourceException::class.java) { Skiplagged { recorded("error") }.resolve("ZZZ") }
        assertTrue(e.message!!.contains("not recognized"))
        assertThrows(SourceException::class.java) { Skiplagged { """{"result":{"structuredContent":{}}}""" }.resolve("x") }
    }

    @Test fun limitMessagesMeanWait() {
        assertEquals(42L, Skiplagged.waitSeconds("Rate limit reached. Try again in 42 seconds."))
        assertEquals(3600L, Skiplagged.waitSeconds("Too many requests"))
        assertEquals(3L, Skiplagged.waitSeconds("Flight search is busy right now. Try again in 3 seconds."))
        assertNull(Skiplagged.waitSeconds("The destination was not recognized."))
    }

    @Test fun onlySkiplaggedLinksOpen() {
        assertTrue(Skiplagged.safeLink("https://skiplagged.com/flights/ORD/RIX"))
        listOf("http://skiplagged.com/", "https://skiplagged.com.evil.net/", "intent://x", "https://evil.net/skiplagged.com").forEach { assertFalse(it, Skiplagged.safeLink(it)) }
    }

    @Test fun windows() {
        assertEquals(day("2026-12-27")..day("2027-06-26"), Settings(months = 6).window(today))
        assertEquals(today.plusDays(330), Settings(months = 12).window(today)!!.endInclusive)
        assertEquals(day("2026-12-27")..day("2027-01-05"), Settings(months = 0, from = "2026-01-01", to = "2027-01-05").window(today))
        assertNull(Settings(months = 0, from = "2027-02-01", to = "2027-01-05").window(today))
        assertNull(Settings(months = 0, from = "soon", to = "2027-01-05").window(today))
    }

    @Test fun calendarRequestsCoverEveryDay() {
        for (m in listOf(1, 3, 6, 12)) {
            val w = Settings(months = m).window(today)!!
            val c = Deals.centers(w)
            var d = w.start
            while (d <= w.endInclusive) { assertTrue("$m $d", c.any { d in it.minusDays(30)..it.plusDays(29) }); d = d.plusDays(1) }
            assertTrue(c.size <= 6)
        }
    }

    /** Serves made-up prices: [quick] for the calendar, [live] for searches. */
    private class Fake(val quick: (LocalDate) -> Int, val live: (LocalDate) -> Int? = quick, val stay: (Int) -> Int = { 0 }) : FareSource {
        var nightsSearched = 0
        override fun returns(from: String, to: String, leave: LocalDate, nights: Int) =
            (0L..40L).associate { leave.plusDays(it) to quick(leave) + stay(it.toInt()) }
        val searched = mutableListOf<LocalDate>()
        var calendars = 0
        override fun calendar(from: String, to: String, around: LocalDate, nights: Int): Map<LocalDate, Int> {
            calendars++
            return (-30L..30L).associate { around.plusDays(it) to quick(around.plusDays(it)) }
        }
        override fun search(from: String, to: String, date: LocalDate, nights: Int, s: Settings): List<Fare> {
            searched += date; nightsSearched = nights
            return listOfNotNull(live(date)?.let { Fare(it, "X", from, to, "${date}T10:00", "${date}T20:00", "10h", 0, false, false, null, "https://skiplagged.com/") })
        }
        override fun resolve(name: String) = name
    }
    private fun RouteResult.deal(d: Destination = Destination("RIX"), s: Settings = Settings()) = Deals.judge(s, d, board).deal
    private fun check(f: Fake, s: Settings = Settings(), d: Destination = Destination("RIX"), h: History = History(), on: LocalDate = today) =
        Checker(f, {}) {}.check(s, d, h, on, 0)

    @Test fun ordinaryPricesAreNotDeals() {
        val f = Fake({ 500 })
        val r = check(f)
        assertFalse(r.deal())
        assertEquals(500, r.board.usual)
        assertEquals(1, f.searched.size)
        assertEquals(4, f.calendars)
    }

    @Test fun aSuddenDropIsADealOnTheFirstDay() {
        val r = check(Fake({ if (it == day("2027-03-03")) 300 else 500 }))
        assertTrue(r.deal())
        assertEquals("2027-03-03", "${r.board.fare!!.date}")
    }

    @Test fun aStalePriceIsNotADeal() = assertFalse(check(Fake({ if (it == day("2027-03-03")) 300 else 500 }, { 500 })).deal())

    @Test fun cheapSeasonIsNotADeal() = assertFalse(check(Fake({ if (it < day("2027-03-15")) 400 else 900 })).deal())

    @Test fun aDropInTheExpensiveSeasonIsFound() {
        val drop = day("2027-06-10")
        val r = check(Fake({ if (it == drop) 500 else if (it < day("2027-03-15")) 400 else 900 }))
        assertTrue(r.deal())
        assertEquals(drop, r.board.fare!!.date)
    }

    @Test fun aSaleAcrossAllDatesIsFoundOnceThereIsHistory() {
        val h = check(Fake({ 500 })).history
        assertFalse(check(Fake({ 300 })).deal())
        val r = check(Fake({ 300 }), h = h, on = today.plusDays(1))
        assertTrue(r.deal())
        assertEquals(500, r.board.usual)
    }

    @Test fun capAlwaysCounts() {
        assertTrue(check(Fake({ 500 }), d = Destination("RIX", 500)).deal(Destination("RIX", 500)))
        assertFalse(check(Fake({ 500 }), d = Destination("RIX", 499)).deal(Destination("RIX", 499)))
    }

    @Test fun filtersLearnTheirOwnUsualPrice() {
        val s = Settings(maxStops = 0)
        var h = History()
        repeat(5) { h = check(Fake({ 400 }, { 800 }), s, h = h, on = today.plusDays(it.toLong())).history }
        val f = Fake({ 400 }, { 520 })
        val r = check(f, s, h = h, on = today.plusDays(5))
        assertEquals(800, r.board.usual)
        assertTrue(r.deal())
        assertEquals(4, f.searched.size)
    }

    @Test fun noMatchingFlightsIsExplained() = assertNotNull(check(Fake({ 400 }, { null })).board.error)

    @Test fun sameFareIsAnnouncedOnce() {
        val f = Fake({ 300 }).search("ORD", "RIX", day("2027-03-03"), 0, Settings())[0]
        val before = listOf(Alerted(1000, "2027-03-03", 300))
        assertFalse(Deals.isNews(f, before, 2000))
        assertTrue(Deals.isNews(f.copy(price = 250), before, 2000))
        assertFalse(Deals.isNews(f.copy(departs = "2027-03-09T10:00"), before, 2000))
        assertTrue(Deals.isNews(f.copy(departs = "2027-05-09T10:00"), before, 2000))
        assertTrue(Deals.isNews(f, before, 1000 + 8 * 86_400_000L))
    }

    @Test fun everythingSurvivesSaving() {
        val r = check(Fake({ if (it == day("2027-03-03")) 300 else 500 }))
        val s = AppState(Settings(destinations = listOf(Destination("RIX", 350, 500, 900), Destination("SEA")), nightsMin = 5, nightsMax = 9, hue = 200, strength = 10), mapOf("RIX" to r.board, "SEA" to Board("k", 0, error = "x")),
            listOf(LogLine(5, "a", true, "https://skiplagged.com/"), LogLine(6, "b")), mapOf("RIX" to listOf(Alerted(1, "2027-03-03", 300))), 77)
        assertEquals(s, Json.read(Json.write(s)))
        assertEquals(r.history, History.read(r.history.write()))
    }

    @Test fun aShortBusyIsWaitedOutAndALongOneEndsTheCheck() {
        fun flaky(times: Int, seconds: Long): FareSource = object : FareSource by Fake({ 500 }) {
            var left = times
            override fun search(from: String, to: String, date: LocalDate, nights: Int, s: Settings): List<Fare> {
                if (left-- > 0) throw SlowDownException(seconds, "busy")
                return Fake({ 500 }).search(from, to, date, nights, s)
            }
        }
        val slept = mutableListOf<Long>()
        fun run(f: FareSource) = Checker(f, { slept += it }) {}.check(Settings(), Destination("RIX"), History(), today, 0)
        assertNotNull(run(flaky(2, 3)).board.fare)
        assertEquals(listOf(10_000L, 30_000L), slept)
        assertThrows(SlowDownException::class.java) { run(flaky(3, 3)) }
        slept.clear()
        assertThrows(SlowDownException::class.java) { run(flaky(1, 600)) }
        assertTrue(slept.isEmpty())
    }

    @Test fun neverMoreThanEightRequestsAMinute() {
        var now = 0L
        val sent = mutableListOf<Long>()
        val pace = Pace({ now }, { now += it })
        repeat(45) { pace.next(); sent += now; now += 300 }
        assertTrue(sent.all { t -> sent.count { it in t until t + 60_000 } <= 8 })
        assertTrue("one route stays quick", sent[5] < 10_000)
    }

    @Test fun readsReturnDays() {
        val r = Skiplagged { recorded("returns") }.returns("ORD", "ICN", day("2027-03-10"), 7)
        assertEquals(1017, r[day("2027-03-15")])
        assertEquals(1014, r[day("2027-03-21")])
    }

    @Test fun roundTripFaresHaveTheRightDaysAndFlights() {
        val f = Skiplagged { recorded("search_roundtrip") }.search("ORD", "SEA", day("2027-01-27"), 4, Settings())
        assertEquals(listOf(233, 244, 244), f.map { it.price })
        assertTrue(f.all { it.date == day("2027-01-27") && it.returns!!.startsWith("2027-01-31") && it.nights == 4 })
        assertEquals("F9 3171, F9 605", f[0].flights)
        assertEquals("AS 583, F9 2408, F9 2146", f[2].flights)
        assertEquals("WED JAN 27, 2027 8:00 AM", moment(f[2].departs))
        assertEquals("SUN JAN 31, 2027 11:58 AM", moment(f[2].returns!!))
        assertEquals("SUN JAN 31, 2027", moment(f[0].returns!!))
    }

    @Test fun googleSearchesTheRealTicket() {
        val f = Skiplagged { recorded("search") }.search("ORD", "TYO", day("2027-02-08"), 0, Settings())[0]
        assertEquals("CGK", f.ticketTo)
        assertEquals("UA 881, NH 855", f.flights)
        assertTrue(googleFlights("ORD", "TYO", f).endsWith("q=Flights%20from%20ORD%20to%20CGK%20on%202027-02-08%20one%20way"))
        assertTrue(googleFlights("ORD", "TYO", f.copy(ticketTo = null, returns = "2027-02-15T10:00")).endsWith("to%20TYO%20on%202027-02-08%20through%202027-02-15"))
    }

    @Test fun findsTheCheapestStayInTheRange() {
        val s = Settings(nightsMin = 5, nightsMax = 9)
        val f = Fake({ 500 }, stay = { if (it == 9) -40 else if (it == 10) -200 else 0 })
        val r = check(f, s)
        assertEquals(9, f.nightsSearched)
        assertEquals(1, f.searched.size)
        assertEquals(500, r.board.usual)
        val exact = Fake({ 500 }).also { check(it, Settings(nightsMin = 6, nightsMax = 6)) }
        assertEquals(6, exact.nightsSearched)
    }

    @Test fun ownUsualPriceReplacesTheLearnedOne() {
        val d = Destination("RIX", ownOneWay = 800)
        val r = check(Fake({ 500 }), d = d)
        assertEquals(500, r.board.usual)
        assertTrue(r.deal(d))
        assertFalse(r.deal(Destination("RIX", ownReturn = 800)))
        assertFalse(r.deal(d.withOwn(Settings(), null)))
    }

    @Test fun saysWhatTheUsualPriceIsBasedOn() {
        val h = check(Fake({ 500 })).history
        val b = check(Fake({ if (it == day("2027-03-03")) 300 else 500 }), h = h, on = today.plusDays(1)).board.basis!!
        assertEquals(Basis(500, 500, 31, 1, false), b)
    }

    @Test fun settingsFromVersionOneStillLoad() {
        val old = """{"settings":{"home":"ORD","months":6,"from":"","to":"","nights":7,"maxStops":2,"hiddenCity":true,"margin":40,"everyHours":24,"destinations":[{"code":"SEA","cap":90}]},
            "boards":{"SEA":{"key":"ORD-SEA-n7-s2-h1-6--","checkedAt":5,"usual":244,"deal":false,"months":[{"m":"2027-01","p":207}],
            "fare":{"price":207,"airlines":"X","from":"ORD","to":"SEA","departs":"2027-01-27T06:00","arrives":"2027-01-27T12:18","duration":"8h","stops":1,"hidden":false,"separate":false,"link":"https://skiplagged.com/"}}},
            "log":[],"alerted":{},"pausedUntil":0}"""
        val s = Json.read(old)
        assertEquals(7 to 7, s.settings.nightsMin to s.settings.nightsMax)
        assertEquals(40, s.settings.margin)
        assertEquals(s.settings.boardKey("SEA"), s.boards["SEA"]!!.key)
        assertEquals("ORD-SEA-n7-s2-h1", s.settings.historyKey("SEA"))
        assertEquals(207, s.boards["SEA"]!!.fare!!.price)
    }

    @Test fun oldHistoryIsForgotten() {
        val h = History(mapOf(today.minusDays(60) to mapOf(today to 1))).plus(today, mapOf(today to 2), null)
        assertEquals(setOf(today), h.calendar.keys)
    }

    @Test fun networkTroubleIsNotSwallowed() {
        assertThrows(IOException::class.java) { Skiplagged { throw IOException("offline") }.resolve("Riga") }
    }
}
