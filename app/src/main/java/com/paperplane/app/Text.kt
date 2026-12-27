package com.paperplane.app

import com.paperplane.app.core.Fare
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val DAY = DateTimeFormatter.ofPattern("EEE MMM d, yyyy", Locale.US)
private val STAMP = DateTimeFormatter.ofPattern("MMM d h:mm a", Locale.US)
private val MONTH = DateTimeFormatter.ofPattern("MMM yyyy", Locale.US)

private val CLOCK = DateTimeFormatter.ofPattern("h:mm a", Locale.US)

/** "WED JAN 27, 2027". The year is always written in full: "27 JAN 27" was easy to misread. */
fun shortDate(iso: String): String = LocalDate.parse(iso.take(10)).format(DAY).uppercase()
fun stamp(at: Long): String = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).format(STAMP).uppercase()
fun monthName(ym: String): String = LocalDate.parse("$ym-01").format(MONTH).uppercase()
fun clock(iso: String): String = LocalDateTime.parse(iso).format(CLOCK)
/** "WED JAN 27, 2027 8:00 AM", without the time if only the day is known. */
fun moment(iso: String): String = shortDate(iso) + if (iso.length > 10) " ${clock(iso)}" else ""

/**
 * A Google Flights search for the same trip. A one-way hidden-city ticket is only sold to its real last stop,
 * so that is what has to be searched for to see the same price.
 */
fun googleFlights(home: String, code: String, f: Fare): String {
    val to = f.ticketTo ?: code
    val back = f.returns?.let { " through ${it.take(10)}" } ?: " one way"
    return "https://www.google.com/travel/flights?curr=USD&hl=en&q=" + java.net.URLEncoder.encode("Flights from $home to $to on ${f.departs.take(10)}$back", "UTF-8").replace("+", "%20")
}

fun stopsText(n: Int) = when (n) { 0 -> "NONSTOP"; 1 -> "1 STOP"; else -> "$n STOPS" }
fun off(price: Int, usual: Int?): String = if (usual != null && usual > price) " -${(usual - price) * 100 / usual}%" else ""
fun describe(f: Fare): String = listOfNotNull(
    stopsText(f.stops), f.duration.uppercase(), "HIDDEN-CITY".takeIf { f.hiddenCity }, "SEPARATE TICKETS".takeIf { f.separateTickets },
).joinToString(" / ")

/** Names for codes people are likely to add. Anything else just shows its code. */
private val PLACES = mapOf(
    "ORD" to "CHICAGO O'HARE", "MDW" to "CHICAGO MIDWAY", "CHI" to "CHICAGO", "RIX" to "RIGA, LATVIA", "ICN" to "SEOUL, KOREA", "SEL" to "SEOUL, KOREA",
    "PUS" to "BUSAN, KOREA", "TYO" to "TOKYO, JAPAN", "NRT" to "TOKYO NARITA", "HND" to "TOKYO HANEDA", "OSA" to "OSAKA, JAPAN", "KIX" to "OSAKA, JAPAN",
    "FUK" to "FUKUOKA, JAPAN", "CTS" to "SAPPORO, JAPAN", "SEA" to "SEATTLE", "SFO" to "SAN FRANCISCO", "LAX" to "LOS ANGELES", "NYC" to "NEW YORK",
    "JFK" to "NEW YORK JFK", "MIA" to "MIAMI", "DEN" to "DENVER", "LAS" to "LAS VEGAS", "HNL" to "HONOLULU", "LON" to "LONDON", "LHR" to "LONDON HEATHROW",
    "PAR" to "PARIS", "CDG" to "PARIS", "ROM" to "ROME", "FCO" to "ROME", "BCN" to "BARCELONA", "MAD" to "MADRID", "LIS" to "LISBON", "AMS" to "AMSTERDAM",
    "BER" to "BERLIN", "WAW" to "WARSAW", "VNO" to "VILNIUS", "TLL" to "TALLINN", "HEL" to "HELSINKI", "KEF" to "REYKJAVIK", "BKK" to "BANGKOK",
    "TPE" to "TAIPEI", "HKG" to "HONG KONG", "SIN" to "SINGAPORE", "SYD" to "SYDNEY", "MEX" to "MEXICO CITY", "CUN" to "CANCUN",
)
fun place(code: String): String = PLACES[code] ?: ""
