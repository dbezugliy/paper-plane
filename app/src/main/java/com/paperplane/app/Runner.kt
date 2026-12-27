package com.paperplane.app

import com.paperplane.app.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import java.io.IOException
import java.time.LocalDate

/** Runs checks one at a time, slowly on purpose. */
class Runner(private val app: App) {
    data class Progress(val code: String, val index: Int, val total: Int)

    val progress = MutableStateFlow<Progress?>(null)
    /** One line under the header: why a check did not run, for example. */
    val message = MutableStateFlow<String?>(null)

    private val source: FareSource = Skiplagged()
    private val busy = Mutex()
    private val pace = Pace(System::currentTimeMillis, Thread::sleep)

    private var work: Deferred<Boolean>? = null

    /** Stops the current check, manual or automatic. Finished routes keep their results. */
    fun stop() { work?.cancel() }

    /** Checks [codes]. Returns false when it was cut short and trying again later makes sense. */
    suspend fun run(codes: List<String>, manual: Boolean): Boolean {
        if (work?.isActive == true) return true
        val mine = app.scope.async { check(codes, manual) }.also { work = it }
        return try { mine.await() } catch (e: CancellationException) {
            mine.cancel()
            currentCoroutineContext().ensureActive()   // the system ended the job or service
            true                                       // the user pressed STOP
        }
    }

    private suspend fun check(codes: List<String>, manual: Boolean): Boolean {
        if (!busy.tryLock()) return true
        try {
            message.value = null
            val s = app.store.state.value.settings
            val now = System.currentTimeMillis()
            val paused = app.store.state.value.pausedUntil
            if (paused > now) { if (manual) message.value = "SKIPLAGGED ASKED US TO WAIT UNTIL ${stamp(paused)}"; return false }
            if (s.window(LocalDate.now()) == null) { if (manual) message.value = "TRAVEL DATES ARE NOT VALID. FIX THEM IN CONFIG."; return true }

            // An automatic check that was cut short picks up where it stopped. A manual one skips fresh results.
            val fresh = if (manual) MANUAL_COOLDOWN else s.everyHours * 3_600_000L / 2
            val due = s.destinations.filter { it.code in codes }.filter { d ->
                val b = app.store.state.value.boards[d.code]
                b == null || b.key != s.boardKey(d.code) || b.error != null || now - b.checkedAt !in 0 until fresh
            }
            if (due.isEmpty()) { if (manual) message.value = "ALREADY CHECKED IN THE LAST 5 MIN"; return true }

            var failures = 0
            due.forEachIndexed { i, d ->
                progress.value = Progress(d.code, i + 1, due.size)
                try {
                    val key = s.historyKey(d.code)
                    val result = runInterruptible(Dispatchers.IO) {
                        Checker(source, pause = pace::next).check(s, d, app.store.history(key), LocalDate.now(), System.currentTimeMillis())
                            .also { app.store.saveHistory(key, it.history) }
                    }
                    record(s, d, result.board, manual)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: SlowDownException) {
                    val until = System.currentTimeMillis() + e.seconds.coerceIn(60, 7 * 86_400) * 1000
                    app.store.update { it.copy(pausedUntil = until).logged(LogLine(System.currentTimeMillis(), "PAUSED UNTIL ${stamp(until)}: ${e.message}")) }
                    if (manual) message.value = "SKIPLAGGED ASKED US TO WAIT UNTIL ${stamp(until)}"
                    return false
                } catch (e: IOException) {
                    failed(s, d, "NO CONNECTION TO SKIPLAGGED")
                    if (++failures == 2) return false
                } catch (e: SourceException) {
                    failed(s, d, e.message ?: "CHECK FAILED")
                }
            }
            return failures == 0
        } finally {
            progress.value = null
            busy.unlock()
        }
    }

    suspend fun resolve(name: String): String? = try {
        runInterruptible(Dispatchers.IO) { pace.next(); source.resolve(name) }
    } catch (e: SourceException) { message.value = e.message; null
    } catch (e: SlowDownException) { message.value = "TOO MANY REQUESTS. TYPE THE 3-LETTER CODE INSTEAD."; null
    } catch (e: IOException) { message.value = "NO CONNECTION. TYPE THE 3-LETTER CODE INSTEAD."; null }

    private fun record(s: Settings, d: Destination, board: Board, manual: Boolean) {
        val now = board.checkedAt
        val fare = board.fare
        val before = app.store.state.value.alerted[d.code].orEmpty().filter { now - it.at < 7 * 86_400_000L }
        val v = Deals.judge(s, d, board)
        val news = v.deal && fare != null && Deals.isNews(fare, before, now)
        app.store.update { st ->
            if (st.settings.destinations.none { it.code == d.code }) return@update st   // removed while checking
            val line = when {
                fare == null -> LogLine(now, "${d.code} ${board.error}")
                v.deal -> LogLine(now, "DEAL ${s.home}>${d.code} $${fare.price} ${shortDate(fare.departs)}${off(fare.price, v.usual)}", true, fare.link)
                else -> LogLine(now, "${s.home}>${d.code} $${fare.price} ${shortDate(fare.departs)}", false, fare.link)
            }
            st.copy(
                boards = st.boards + (d.code to board),
                alerted = if (news) st.alerted + (d.code to before + Alerted(now, "${fare!!.date}", fare.price)) else st.alerted,
            ).logged(line)
        }
        if (news && !(manual && app.visible)) app.notifyDeal(s.home, d.code, fare!!, v.usual)
    }

    /** Keeps the last good fare on the board and says what went wrong. */
    private fun failed(s: Settings, d: Destination, why: String) = app.store.update { st ->
        val key = s.boardKey(d.code)
        val old = st.boards[d.code]?.takeIf { it.key == key } ?: Board(key, 0)
        st.copy(boards = st.boards + (d.code to old.copy(error = why))).logged(LogLine(System.currentTimeMillis(), "${d.code} $why"))
    }

    private fun AppState.logged(line: LogLine) = copy(log = (listOf(line) + log).take(200))

    private companion object {
        const val MANUAL_COOLDOWN = 5 * 60_000L
    }
}
