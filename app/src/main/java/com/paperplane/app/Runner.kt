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
    data class Progress(val code: String, val index: Int, val total: Int, val waiting: List<String>)

    val progress = MutableStateFlow<Progress?>(null)
    /** One line under the header: why a check did not run, for example. */
    val message = MutableStateFlow<String?>(null)

    private val busy = Mutex()
    private val pace = Pace(System::currentTimeMillis, Thread::sleep, app.store.sent(), app.store::saveSent)
    private val source: FareSource = Skiplagged(app.answers, pace::next)

    private var work: Deferred<Boolean>? = null

    /** Stops the current check, manual or automatic. Finished routes keep their results. */
    fun stop() {
        app.store.update { it.copy(resume = emptyList()) }
        work?.cancel()
    }

    private fun drop(codes: List<String>) = app.store.update { it.copy(resume = it.resume - codes.toSet()) }

    /** Leaves a waiting route as it is. */
    fun forget(code: String) = app.store.update { it.copy(resume = it.resume - code) }

    /**
     * Checks [codes]. [routine] is the regular automatic check, which skips routes that were checked not long ago.
     * Returns false when trying again later makes sense. After a pause that happens by itself: see [AppState.resume].
     */
    suspend fun run(codes: List<String>, manual: Boolean, routine: Boolean = false): Boolean {
        if (work?.isActive == true) return manual
        val mine = app.scope.async { check(codes, manual, routine) }.also { work = it }
        return try { mine.await() } catch (e: CancellationException) {
            mine.cancel()
            currentCoroutineContext().ensureActive()   // the system ended the job or service
            true                                       // the user pressed STOP
        }
    }

    private suspend fun check(codes: List<String>, manual: Boolean, routine: Boolean): Boolean {
        if (!busy.tryLock()) return true
        try {
            message.value = null
            val s = app.store.state.value.settings
            val now = System.currentTimeMillis()
            val paused = app.store.state.value.pausedUntil
            if (paused > now) { later(codes, paused); return true }

            // An automatic check that was cut short picks up where it stopped. A manual one skips fresh results.
            val fresh = if (routine) s.everyHours * 3_600_000L / 2 else MANUAL_COOLDOWN
            val due = s.destinations.filter { it.code in codes }.filter { d ->
                val b = app.store.state.value.boards[d.code]
                b == null || b.key != d.boardKey(s.home) || b.error != null || b.partial || now - b.checkedAt !in 0 until fresh
            }
            app.store.update { st -> st.copy(resume = st.resume.filter { c -> c !in codes || due.any { it.code == c } }) }
            if (due.isEmpty()) { if (manual) message.value = "ALREADY CHECKED IN THE LAST 5 MIN"; return true }

            var failures = 0
            due.forEachIndexed { i, d ->
                progress.value = Progress(d.code, i + 1, due.size, due.drop(i + 1).map { it.code })
                try {
                    val key = d.historyKey(s.home)
                    val result = runInterruptible(Dispatchers.IO) {
                        Checker(source).check(s.home, d, app.store.history(key), LocalDate.now(), System.currentTimeMillis())
                            .also { app.store.saveHistory(key, it.history) }
                    }
                    record(s, d, result.board, manual)
                    result.stopped?.let { throw it }
                    app.answers.forget(Skiplagged.SEARCH)
                    app.store.update { it.copy(strikes = 0) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: SlowDownException) {
                    pause(e, due.drop(i).map { it.code })
                    return true
                } catch (e: IOException) {
                    failed(s, d, "NO CONNECTION TO SKIPLAGGED")
                    if (++failures == 2) { drop(codes); return false }
                } catch (e: SourceException) {
                    failed(s, d, e.message ?: "CHECK FAILED")
                }
                forget(d.code)
            }
            return failures == 0
        } catch (e: CancellationException) {
            throw e
        } catch (e: RuntimeException) {
            drop(codes)   // or the app would keep trying
            throw e
        } finally {
            progress.value = null
            busy.unlock()
        }
    }

    private fun pause(e: SlowDownException, left: List<String>) {
        val now = System.currentTimeMillis()
        val strikes = app.store.state.value.strikes + if (e.own) 0 else 1
        // If they keep refusing, wait longer each time: 1, 2, 4... minutes, up to an hour.
        val least = if (e.own) 1 else 60L shl (strikes - 1).coerceIn(0, 6)
        val until = now + maxOf(e.seconds, minOf(least, 3600)).coerceIn(1, 7 * 86_400) * 1000
        app.store.update { it.copy(pausedUntil = until, strikes = strikes).logged(LogLine(now, "PAUSED UNTIL ${stamp(until)}: ${e.message}")) }
        later(left, until)
    }

    /** The app picks these up itself while it is open, otherwise the job does. */
    private fun later(codes: List<String>, at: Long) {
        app.store.update { it.copy(resume = (it.resume + codes).distinct()) }
        AutoCheckJob.resume(app, at)
    }

    suspend fun resolve(name: String): String? = try {
        runInterruptible(Dispatchers.IO) { source.resolve(name) }
    } catch (e: SourceException) { message.value = e.message; null
    } catch (e: SlowDownException) { message.value = "TOO MANY REQUESTS. TYPE THE 3-LETTER CODE INSTEAD."; null
    } catch (e: IOException) { message.value = "NO CONNECTION. TYPE THE 3-LETTER CODE INSTEAD."; null }

    private fun record(s: Settings, d: Destination, board: Board, manual: Boolean) {
        val now = board.checkedAt
        val fare = board.fare
        val before = app.store.state.value.alerted[d.code].orEmpty().filter { now - it.at < 7 * 86_400_000L }
        val v = Deals.judge(d, board)
        val news = v.deal && fare != null && Deals.isNews(fare, before, now)
        app.store.update { st ->
            if (st.settings.destinations.none { it.code == d.code }) return@update st   // removed while checking
            val line = when {
                fare == null -> LogLine(now, "${d.code} ${board.quick?.let { "ABOUT $${it.price}, NOT CONFIRMED YET" } ?: board.error}")
                v.deal -> LogLine(now, "DEAL ${s.home}>${d.code} $${fare.price} ${shortDate(fare.departs)}${off(fare.price, v.usual)}", true, fare.link)
                else -> LogLine(now, "${s.home}>${d.code} $${fare.price} ${shortDate(fare.departs)}", false, fare.link)
            }
            st.copy(
                boards = st.boards + (d.code to board.over(st.boards[d.code])),
                alerted = if (news) st.alerted + (d.code to before + Alerted(now, "${fare!!.date}", fare.price)) else st.alerted,
            ).logged(line)
        }
        if (news && !(manual && app.visible)) app.notifyDeal(s.home, d.code, fare!!, v.usual)
    }

    /** Keeps the last good fare on the board and says what went wrong. */
    private fun failed(s: Settings, d: Destination, why: String) = app.store.update { st ->
        val key = d.boardKey(s.home)
        val old = st.boards[d.code]?.takeIf { it.key == key } ?: Board(key, 0)
        st.copy(boards = st.boards + (d.code to old.copy(error = why))).logged(LogLine(System.currentTimeMillis(), "${d.code} $why"))
    }

    private fun AppState.logged(line: LogLine) = copy(log = (listOf(line) + log).take(200))

    private companion object {
        const val MANUAL_COOLDOWN = 5 * 60_000L
    }
}
