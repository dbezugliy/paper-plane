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
        val f = Skiplagged { recorded("search") }.search("ORD", "TYO", day("2027-02-08"), 0, Plan())
        assertEquals(listOf(448, 448, 451), f.map { it.price })
        assertTrue(f[0].hiddenCity)
        assertEquals(0, f[0].stops)
        assertEquals("HND", f[0].toAirport)
        assertEquals("2027-02-08T13:05", f[0].departs)
        assertTrue(f[0].link.startsWith("https://skiplagged.com/flights/"))
    }

    @Test fun roundTripsAlwaysShowWhenYouReturn() =
        assertEquals("2027-02-22", Skiplagged { recorded("search") }.search("ORD", "TYO", day("2027-02-08"), 14, Plan())[0].returns)

    @Test fun hiddenCityFaresAreDroppedWhenOff() =
        assertTrue(Skiplagged { recorded("search") }.search("ORD", "TYO", day("2027-02-08"), 0, Plan(hiddenCity = false)).isEmpty())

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
        assertEquals(day("2026-12-27")..day("2027-06-26"), Plan(months = 6).window(today))
        assertEquals(today.plusDays(330), Plan(months = 12).window(today)!!.endInclusive)
        assertEquals(day("2026-12-27")..day("2027-01-05"), Plan(months = 0, from = "2026-01-01", to = "2027-01-05").window(today))
        assertNull(Plan(months = 0, from = "2027-02-01", to = "2027-01-05").window(today))
        assertNull(Plan(months = 0, from = "soon", to = "2027-01-05").window(today))
    }

    @Test fun calendarRequestsCoverEveryDay() {
        for (m in listOf(1, 3, 6, 12)) {
            val w = Plan(months = m).window(today)!!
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
        override fun search(from: String, to: String, date: LocalDate, nights: Int, plan: Plan): List<Fare> {
            searched += date; nightsSearched = nights
            return listOfNotNull(live(date)?.let { Fare(it, "X", from, to, "${date}T10:00", "${date}T20:00", "10h", 0, false, false, null, "https://skiplagged.com/") })
        }
        override fun resolve(name: String) = name
    }
    private fun RouteResult.deal(d: Destination = Destination("RIX")) = Deals.judge(Route("ORD", d), board).deal
    private fun check(f: Fake, p: Plan = Plan(), d: Destination = Destination("RIX", plan = p), h: History = History(), on: LocalDate = today) =
        Checker(f) {}.check(Route("ORD", d), h, on, 0)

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
        assertTrue(check(Fake({ 500 }), d = Destination("RIX", cap = 500)).deal(Destination("RIX", cap = 500)))
        assertFalse(check(Fake({ 500 }), d = Destination("RIX", cap = 499)).deal(Destination("RIX", cap = 499)))
    }

    @Test fun filtersKnowTheUsualPriceAfterOneCheck() {
        val p = Plan(maxStops = 0)
        val f = Fake({ 400 }, { 800 })
        val first = check(f, p)
        assertEquals(800, first.board.usual)
        assertFalse(first.deal())
        assertEquals(Basis(800, 800, 3, 1, true), first.board.basis)
        assertEquals(5, f.searched.size)
        // A second day adds dates it has not looked at, and a drop is a deal.
        val second = check(Fake({ 400 }, { 520 }), p, h = first.history.plus(today, emptyMap(), mapOf(day("2027-02-01") to 800)), on = today.plusDays(1))
        assertEquals(4 + 3, second.board.basis!!.count)
        assertEquals(800, second.board.usual)
        assertTrue(second.deal())
    }

    @Test fun aDollarLimitReplacesThePercentage() {
        val f = { Fake({ if (it == day("2027-03-03")) 300 else 500 }) }
        assertTrue(check(f(), d = Destination("RIX", 30)).deal())
        assertFalse(check(f(), d = Destination("RIX", 45)).deal(Destination("RIX", 45)))
        val d = Destination("RIX", 30, cap = 250)
        assertFalse(check(f(), d = d).deal(d))
    }

    @Test fun noMatchingFlightsIsExplained() = assertNotNull(check(Fake({ 400 }, { null })).board.error)

    @Test fun sameFareIsAnnouncedOnce() {
        val f = Fake({ 300 }).search("ORD", "RIX", day("2027-03-03"), 0, Plan())[0]
        val before = listOf(Alerted(1000, "2027-03-03", 300))
        assertFalse(Deals.isNews(f, before, 2000))
        assertTrue(Deals.isNews(f.copy(price = 250), before, 2000))
        assertFalse(Deals.isNews(f.copy(departs = "2027-03-09T10:00"), before, 2000))
        assertTrue(Deals.isNews(f.copy(departs = "2027-05-09T10:00"), before, 2000))
        assertTrue(Deals.isNews(f, before, 1000 + 8 * 86_400_000L))
    }

    @Test fun everythingSurvivesSaving() {
        val r = check(Fake({ if (it == day("2027-03-03")) 300 else 500 }))
        val s = AppState(Settings(destinations = listOf(Destination("RIX", 45, 350, 500, 900, 450, Plan(0, "2027-01-01", "2027-02-01", 5, 9, 0, false, false, true)), Destination("SEA")), text = Tint(200, 10), lines = Tint(0, 100), alert = Tint(300, 50)), mapOf("RIX" to r.board, "SEA" to Board("k", 0, error = "x")),
            listOf(LogLine(5, "a", true, "https://skiplagged.com/"), LogLine(6, "b")), mapOf("RIX" to listOf(Alerted(1, "2027-03-03", 300))), 77, listOf("SEA"), 2)
        assertEquals(s, Json.read(Json.write(s)))
        assertEquals(r.history, History.read(r.history.write()))
    }

    @Test fun aShortBusyIsWaitedOutAndALongOneEndsTheCheck() {
        fun flaky(times: Int, seconds: Long): FareSource = object : FareSource by Fake({ 500 }) {
            var left = times
            override fun search(from: String, to: String, date: LocalDate, nights: Int, plan: Plan): List<Fare> {
                if (left-- > 0) throw SlowDownException(seconds, "busy")
                return Fake({ 500 }).search(from, to, date, nights, plan)
            }
        }
        val slept = mutableListOf<Long>()
        fun run(f: FareSource) = Checker(f) { slept += it }.check(Route("ORD", Destination("RIX")), History(), today, 0)
        assertNotNull(run(flaky(2, 3)).board.fare)
        assertEquals(listOf(4_000L, 6_000L), slept)
        assertNotNull(run(flaky(6, 3)).stopped)
        slept.clear()
        assertNotNull(run(flaky(1, 600)).stopped)
        assertTrue(slept.isEmpty())
    }

    /** Refuses everything after [allowed] requests. */
    private class Limited(val real: FareSource, var allowed: Int, val refusal: () -> Exception = { SlowDownException(1800, "Too many requests") }) : FareSource {
        private fun <T> one(f: () -> T): T { if (allowed-- <= 0) throw refusal(); return f() }
        override fun calendar(from: String, to: String, around: LocalDate, nights: Int) = one { real.calendar(from, to, around, nights) }
        override fun returns(from: String, to: String, leave: LocalDate, nights: Int) = one { real.returns(from, to, leave, nights) }
        override fun search(from: String, to: String, date: LocalDate, nights: Int, plan: Plan) = one { real.search(from, to, date, nights, plan) }
        override fun resolve(name: String) = name
    }

    @Test fun aCheckCutShortKeepsWhatItFound() {
        val d = Destination("SEA", plan = Plan(nightsMin = 3, nightsMax = 6, maxStops = 0))
        fun run(allowed: Int) = Checker(Limited(Fake({ 200 }, { 300 }), allowed)) {}.check(Route("ORD", d), History(), today, 9)
        assertThrows(SlowDownException::class.java) { run(0) }
        // 4 calendars, 2 return calendars, 2 searches, 3 samples.
        for (n in 1..10) {
            val r = run(n)
            assertTrue("$n", r.stopped is SlowDownException && r.board.partial && r.board.error == null)
            assertTrue("$n", r.board.months.isNotEmpty() && r.history.calendar.getValue(today).isNotEmpty())
            assertEquals("$n", n >= 7, r.board.fare != null)
            assertEquals("$n", n < 7, r.board.quick != null)
        }
        assertEquals(300, run(10).board.usual)
        assertFalse(run(11).board.partial)
        val offline = Checker(Limited(Fake({ 200 }), 5) { IOException("offline") }) {}.check(Route("ORD", d), History(), today, 9)
        assertTrue(offline.stopped is IOException && offline.board.partial)
    }

    @Test fun aPartialResultNeverHidesAnEarlierFare() {
        val fare = Fake({ 300 }).search("ORD", "SEA", day("2027-03-03"), 0, Plan())[0]
        val old = Board("k", 5, fare, 400, Basis(1, 2, 3, 4, false), listOf("2027-01" to 1, "2027-02" to 2))
        val quick = Board("k", 9, months = listOf("2027-02" to 7), partial = true, quick = Quick(7, today, 0))
        val both = quick.over(old)
        assertEquals(listOf(fare, 400, 5L, null, true), listOf(both.fare, both.usual, both.checkedAt, both.quick, both.partial))
        assertEquals(listOf("2027-01" to 1, "2027-02" to 7), both.months)
        assertEquals(quick, quick.over(old.copy(key = "other")))
        assertEquals(250, quick.copy(fare = fare.copy(price = 250)).over(old).fare!!.price)
        assertEquals(both, Json.read(Json.write(AppState(boards = mapOf("SEA" to both)))).boards["SEA"])
    }

    @Test fun continuingAsksOnlyForWhatIsMissing() {
        val known = mutableMapOf<String, String>()
        val answers = object : Answers {
            override fun get(key: String, maxAge: Long) = known[key]
            override fun put(key: String, answer: String) { known[key] = answer }
        }
        var room = 5
        var posts = 0
        val source = Skiplagged(answers, { if (room-- <= 0) throw SlowDownException(1800, "full", own = true) }) { posts++
            recorded(if ("flights_search" in it) "search" else "calendar") }
        fun run() = Checker(source) {}.check(Route("ORD", Destination("TYO", plan = Plan(maxStops = 0))), History(), today, 9)
        assertTrue(run().board.partial)
        assertEquals(5, posts)
        room = 100
        assertFalse(run().board.partial)
        val all = posts
        run()
        assertEquals("nothing is asked twice", all, posts)
        assertEquals(known.size, posts)
        // Refusals are not remembered.
        known.clear()
        assertThrows(SlowDownException::class.java) { Skiplagged(answers) { """{"result":{"isError":true,"content":[{"text":"Too many requests"}]}}""" }.resolve("x") }
        assertTrue(known.isEmpty())
    }

    @Test fun neverMoreThanFortyRequestsAnHour() {
        var now = 0L
        var saved = emptyList<Long>()
        val all = mutableListOf<Long>()
        repeat(200) {
            // A new one each time, as if the app restarted.
            val pace = Pace({ now }, { now += it }, saved) { saved = it }
            try { pace.next(); all += now } catch (e: SlowDownException) { assertTrue(e.own); now += e.seconds * 1000 }
        }
        assertTrue(all.size > 150)
        assertTrue(all.all { t -> all.count { it in t until t + 3_600_000 } <= 40 })
    }

    @Test fun neverMoreThanEightRequestsAMinute() {
        var now = 0L
        val sent = mutableListOf<Long>()
        val pace = Pace({ now }, { now += it })
        repeat(40) { pace.next(); sent += now; now += 300 }
        assertTrue(sent.all { t -> sent.count { it in t until t + 60_000 } <= 8 })
        assertTrue("one route stays quick", sent[5] < 10_000)
    }

    @Test fun readsReturnDays() {
        val r = Skiplagged { recorded("returns") }.returns("ORD", "ICN", day("2027-03-10"), 7)
        assertEquals(1017, r[day("2027-03-15")])
        assertEquals(1014, r[day("2027-03-21")])
    }

    @Test fun roundTripFaresHaveTheRightDaysAndFlights() {
        val f = Skiplagged { recorded("search_roundtrip") }.search("ORD", "SEA", day("2027-01-27"), 4, Plan())
        assertEquals(listOf(233, 244, 244), f.map { it.price })
        assertTrue(f.all { it.date == day("2027-01-27") && it.returns!!.startsWith("2027-01-31") && it.nights == 4 })
        assertEquals("F9 3171, F9 605", f[0].flights)
        assertEquals("AS 583, F9 2408, F9 2146", f[2].flights)
        assertEquals("WED JAN 27, 2027 8:00 AM", moment(f[2].departs))
        assertEquals("SUN JAN 31, 2027 11:58 AM", moment(f[2].returns!!))
        assertEquals("SUN JAN 31, 2027", moment(f[0].returns!!))
    }

    @Test fun googleSearchesTheRealTicket() {
        val f = Skiplagged { recorded("search") }.search("ORD", "TYO", day("2027-02-08"), 0, Plan())[0]
        assertEquals("CGK", f.ticketTo)
        assertEquals("UA 881, NH 855", f.flights)
        assertTrue(googleFlights("ORD", "TYO", f).endsWith("q=Flights%20from%20ORD%20to%20CGK%20on%202027-02-08%20one%20way"))
        assertTrue(googleFlights("ORD", "TYO", f.copy(ticketTo = null, returns = "2027-02-15T10:00")).endsWith("to%20TYO%20on%202027-02-08%20through%202027-02-15"))
    }

    @Test fun findsTheCheapestStayInTheRange() {
        val s = Plan(nightsMin = 5, nightsMax = 9)
        val f = Fake({ 500 }, stay = { if (it == 9) -40 else if (it == 10) -200 else 0 })
        val r = check(f, s)
        assertEquals(9, f.nightsSearched)
        assertEquals(1, f.searched.size)
        assertEquals(500, r.board.usual)
        val exact = Fake({ 500 }).also { check(it, Plan(nightsMin = 6, nightsMax = 6)) }
        assertEquals(6, exact.nightsSearched)
    }

    @Test fun ownUsualPriceReplacesTheLearnedOne() {
        val d = Destination("RIX", ownOneWay = 800)
        val r = check(Fake({ 500 }), d = d)
        assertEquals(500, r.board.usual)
        assertTrue(r.deal(d))
        assertFalse(r.deal(Destination("RIX", ownReturn = 800)))
        assertFalse(r.deal(Route("ORD", d).withOwn(null)))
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
        val d = s.settings.destinations[0]
        assertEquals(Destination("SEA", 30, 90, plan = Plan(nightsMin = 7, nightsMax = 7)), d)
        assertEquals(Route("ORD", d).boardKey, s.boards["SEA"]!!.key)
        assertEquals("ORD-SEA-n7-s2-h1", Route("ORD", d).historyKey)
        assertEquals(207, s.boards["SEA"]!!.fare!!.price)
    }

    @Test fun settingsFromVersionOneOneStillLoad() {
        val s = Json.read("""{"settings":{"home":"ORD","months":3,"from":"","to":"","nightsMin":5,"nightsMax":9,"hue":0,"strength":90,"maxStops":0,"hiddenCity":false,"margin":40,"everyHours":12,
            "destinations":[{"code":"ICN","ownReturn":1100},{"code":"SEA"}]},"boards":{},"log":[],"alerted":{},"pausedUntil":0}""").settings
        val plan = Plan(3, "", "", 5, 9, 0, false)
        assertEquals(listOf(Destination("ICN", 30, ownReturn = 1100, plan = plan), Destination("SEA", 30, plan = plan)), s.destinations)
        assertEquals(Tint(0, 90) to Tint(0, 90), s.text to s.lines)
        assertEquals(AMBER, s.alert)
        assertEquals(Tint(195, 64), Json.read("""{"settings":{"home":"ORD","text":{"hue":38,"strength":70},"destinations":[]},"boards":{},"log":[],"alerted":{},"pausedUntil":0}""").settings.alert)
        assertEquals(12, s.everyHours)
        // Its history file had one number per day, which is no longer used.
        assertEquals(History(), History.read("""{"calendar":{},"live":{"2026-12-26":800}}"""))
    }

    @Test fun oneWayFlightsCanGoEitherWayOrBoth() {
        fun routes(p: Plan) = Destination("SEA", plan = p).routes("ORD").map { "${it.from}>${it.to}" }
        assertEquals(listOf("ORD>SEA"), routes(Plan()))
        assertEquals(listOf("SEA>ORD"), routes(Plan(there = false, back = true)))
        assertEquals(listOf("ORD>SEA", "SEA>ORD"), routes(Plan(back = true)))
        assertEquals("a return is one trip", listOf("ORD>SEA"), routes(Plan(nightsMin = 5, nightsMax = 9, there = false, back = true)))
        assertEquals("never nothing", listOf("ORD>SEA"), routes(Plan(there = false)))
    }

    @Test fun theFlightHomeIsSearchedAndJudgedByItself() {
        val asked = mutableSetOf<String>()
        val fake = Fake({ 500 })
        val source = object : FareSource by fake {
            override fun calendar(from: String, to: String, around: LocalDate, nights: Int) = fake.calendar(from, to, around, nights).also { asked += "$from>$to n$nights" }
            override fun search(from: String, to: String, date: LocalDate, nights: Int, plan: Plan) = fake.search(from, to, date, nights, plan).also { asked += "$from>$to n$nights" }
        }
        val d = Destination("SEA", ownOneWay = 100, ownBack = 800, plan = Plan(back = true))
        val (there, back) = d.routes("ORD")
        val r = Checker(source) {}.check(back, History(), today, 0)
        assertEquals(setOf("SEA>ORD n0"), asked)
        assertEquals("SEA" to "ORD", r.board.fare!!.let { it.fromAirport to it.toAirport })
        assertTrue(Deals.judge(back, r.board).deal)
        assertFalse(Deals.judge(there, r.board).deal)
        assertEquals(d.copy(ownBack = 5), back.withOwn(5))
        assertTrue(there.id != back.id && there.historyKey != back.historyKey && there.boardKey != back.boardKey)
        // Adding the flight home keeps what is known about the flight there.
        assertEquals(Route("ORD", Destination("SEA")).boardKey, there.boardKey)
        assertEquals("SEA", there.id)
    }

    @Test fun sonarAlwaysFillsItsScreen() {
        for (seed in 0..20) for (step in 0..Sonar.TURN * 4) {
            val f = Sonar.frame(step, seed)
            assertEquals(Sonar.ROWS, f.size)
            assertTrue(f.all { row -> row.size == Sonar.COLS && row.all { it.char in ' '..'~' } })
            assertTrue(f.any { row -> row.any { it.char == '#' } })
        }
    }

    @Test fun oldHistoryIsForgotten() {
        val h = History(mapOf(today.minusDays(60) to mapOf(today to 1))).plus(today, mapOf(today to 2))
        assertEquals(setOf(today), h.calendar.keys)
    }

    @Test fun networkTroubleIsNotSwallowed() {
        assertThrows(IOException::class.java) { Skiplagged { throw IOException("offline") }.resolve("Riga") }
    }
}
