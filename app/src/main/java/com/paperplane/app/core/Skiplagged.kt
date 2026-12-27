package com.paperplane.app.core

import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.time.LocalDate
import kotlin.math.roundToInt

/** Where prices come from. Swap the implementation if Skiplagged ever stops being an option. */
interface FareSource {
    /** Lowest recent price per departure day, for about 30 days either side of [around]. */
    fun calendar(from: String, to: String, around: LocalDate, nights: Int): Map<LocalDate, Int>
    /** Live fares for one day, cheapest first. */
    fun search(from: String, to: String, date: LocalDate, s: Settings): List<Fare>
    /** Airport or city code for a typed name. */
    fun resolve(name: String): String
}

/** The source understood us but has no answer, such as an unknown airport. */
class SourceException(message: String) : Exception(message)
/** The source wants us to stop asking for a while. */
class SlowDownException(val seconds: Long, message: String) : Exception(message)

/** Skiplagged's public server for assistants: https://skiplagged.github.io/mcp/ */
class Skiplagged(private val post: (String) -> String = ::httpPost) : FareSource {

    override fun calendar(from: String, to: String, around: LocalDate, nights: Int): Map<LocalDate, Int> {
        val args = JSONObject().put("origin", from).put("destination", to).put("departureDate", "$around")
        if (nights > 0) args.put("returnDate", "${around.plusDays(nights.toLong())}")
        return parse { call("sk_flex_departure_calendar", args).getJSONObject("chart").getJSONArray("points").objects()
            .associate { LocalDate.parse(it.getString("departure")) to it.dollars("usdPrice", "price") }
            .filterValues { it > 0 } }
    }

    override fun search(from: String, to: String, date: LocalDate, s: Settings): List<Fare> {
        val args = JSONObject().put("origin", from).put("destination", to).put("departureDate", "$date")
            .put("sort", "price").put("limit", 5).put("includeHiddenCity", s.hiddenCity)
            .put("maxStops", listOf("none", "one", "many")[s.maxStops.coerceIn(0, 2)])
        if (s.nights > 0) args.put("returnDate", "${date.plusDays(s.nights.toLong())}")
        return parse { call("sk_flights_search", args).getJSONArray("flights").objects().map(::fare) }
            .filter { it.price > 0 && it.stops <= (if (s.maxStops >= 2) 99 else s.maxStops) && (s.hiddenCity || !it.hiddenCity) }
            .sortedBy { it.price }
            // Some round trips leave the return flight open and only give the total.
            .map { if (s.nights > 0 && it.returns == null) it.copy(returns = "${date.plusDays(s.nights.toLong())}") else it }
    }

    override fun resolve(name: String): String =
        parse { call("sk_resolve_iata", JSONObject().put("input", name)).getString("iataCode").uppercase() }

    private fun fare(o: JSONObject): Fare {
        val back = o.optJSONObject("returnFlight")
        val tags = tags(o) + (back?.let(::tags) ?: emptyList())
        return Fare(
            price = o.getJSONObject("price").dollars("usdAmount", "amount"),
            airlines = o.getString("airlines"),
            fromAirport = o.getJSONObject("departure").getString("airport"),
            toAirport = o.getJSONObject("arrival").getString("airport"),
            departs = o.getJSONObject("departure").getString("dateTime").take(16),
            arrives = o.getJSONObject("arrival").getString("dateTime").take(16),
            duration = o.getString("duration"),
            stops = o.optInt("layovers", 0),
            hiddenCity = "hidden-city" in tags,
            separateTickets = "virtual-interline" in tags || o.optString("priceBasis") == "separate_tickets",
            returns = back?.getJSONObject("departure")?.getString("dateTime")?.take(16),
            link = o.getString("deepLink").takeIf(::safeLink) ?: "https://skiplagged.com",
        )
    }

    private fun tags(o: JSONObject): List<String> = o.optJSONArray("attributes")?.let { a -> List(a.length()) { a.getString(it) } } ?: emptyList()

    private fun JSONObject.dollars(first: String, second: String) = (if (has(first)) getDouble(first) else getDouble(second)).roundToInt()

    private fun call(tool: String, args: JSONObject): JSONObject {
        val body = JSONObject().put("jsonrpc", "2.0").put("id", 1).put("method", "tools/call")
            .put("params", JSONObject().put("name", tool).put("arguments", args))
        val text = post(body.toString())
        // The answer is either plain JSON or a stream of "data:" lines, of which the last is the result.
        val json = text.lineSequence().filter { it.startsWith("data:") }.lastOrNull()?.removePrefix("data:") ?: text
        val reply = JSONObject(json)
        reply.optJSONObject("error")?.let { throw SourceException(it.optString("message", "Request refused")) }
        val result = reply.getJSONObject("result")
        if (result.optBoolean("isError")) {
            val why = result.optJSONArray("content").objects().firstOrNull()?.optString("text").orEmpty().ifBlank { "Request refused" }
            waitSeconds(why)?.let { throw SlowDownException(it, why) }
            throw SourceException(why)
        }
        return result.getJSONObject("structuredContent")
    }

    private fun <T> parse(block: () -> T): T = try { block() } catch (e: Exception) {
        // org.json reports trouble with JSONException, dates with DateTimeException.
        if (e is JSONException || e is java.time.DateTimeException) throw SourceException("Unexpected answer from Skiplagged") else throw e
    }

    companion object {
        const val URL = "https://mcp.skiplagged.com/mcp"

        /** Seconds to wait if the message says the server is busy or a limit was reached, otherwise null. */
        fun waitSeconds(message: String): Long? {
            if (!Regex("(?i)rate.?limit|too many|limit (was |is |has been )?reached|busy|try again in \\d+").containsMatchIn(message)) return null
            return Regex("(\\d+) ?s(ec|\\b)").find(message)?.groupValues?.get(1)?.toLongOrNull() ?: 3600
        }

        fun safeLink(link: String): Boolean = try {
            val u = URI(link)
            u.scheme == "https" && (u.host == "skiplagged.com" || u.host.orEmpty().endsWith(".skiplagged.com"))
        } catch (e: Exception) { false }
    }
}

private fun httpPost(body: String): String {
    val c = URI(Skiplagged.URL).toURL().openConnection() as HttpURLConnection
    try {
        c.requestMethod = "POST"
        c.connectTimeout = 15_000
        c.readTimeout = 45_000
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        c.setRequestProperty("Accept", "application/json, text/event-stream")
        c.setRequestProperty("User-Agent", "PaperPlane/1.0 (personal fare watch)")
        c.outputStream.use { it.write(body.toByteArray()) }
        val code = c.responseCode
        if (code == 200) return c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        val wait = c.getHeaderField("Retry-After")?.toLongOrNull()
        when {
            code == 429 || (code == 503 && wait != null) -> throw SlowDownException(wait ?: 3600, "Request limit reached")
            // Refused outright: leave them alone for a day.
            code == 401 || code == 403 -> throw SlowDownException(86_400, "Skiplagged refused access ($code)")
            else -> throw IOException("Skiplagged answered $code")
        }
    } finally { c.disconnect() }
}
