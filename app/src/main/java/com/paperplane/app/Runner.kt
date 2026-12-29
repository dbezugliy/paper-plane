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
    data class Progress(val id: String, val index: Int, val total: Int, val waiting: List<String>)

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

    private fun drop(ids: List<String>) = app.store.update { it.copy(resume = it.resume - ids.toSet()) }

    /** Leaves a waiting route as it is. */
    fun forget(id: String) = app.store.update { it.copy(resume = it.resume - id) }

    /**
     * Checks the routes with these [ids]. [routine] is the regular automatic check, which skips routes that were checked not long ago.
     * Returns false when trying again later makes sense. After a pause that happens by itself: see [AppState.resume].
     */
    suspend fun run(ids: List<String>, manual: Boolean, routine: Boolean = false): Boolean {
        if (work?.isActive == true) return manual
        val mine = app.scope.async { check(ids, manual, routine) }.also { work = it }
        return try { mine.await() } catch (e: CancellationException) {
            mine.cancel()
            currentCoroutineContext().ensureActive()   // the system ended the job or service
            true                                       // the user pressed STOP
        }
    }

    private suspend fun check(ids: List<String>, manual: Boolean, routine: Boolean): Boolean {
        if (!busy.tryLock()) return true
        try {
            message.value = null
            val s = app.store.state.value.settings
            val now = System.currentTimeMillis()
            val paused = app.store.state.value.pausedUntil
            if (paused > now) { later(ids, paused); return true }

            // An automatic check that was cut short picks up where it stopped. A manual one skips fresh results.
            val fresh = if (routine) s.everyHours * 3_600_000L / 2 else MANUAL_COOLDOWN
            val due = s.routes.filter { it.id in ids }.filter { r ->
                val b = app.store.state.value.boards[r.id]
                b == null || b.key != r.boardKey || b.error != null || b.partial || now - b.checkedAt !in 0 until fresh
            }
            app.store.update { st -> st.copy(resume = st.resume.filter { id -> id !in ids || due.any { it.id == id } }) }
            if (due.isEmpty()) { if (manual) message.value = "ALREADY CHECKED IN THE LAST 5 MIN"; return true }

            var failures = 0
            due.forEachIndexed { i, r ->
                progress.value = Progress(r.id, i + 1, due.size, due.drop(i + 1).map { it.id })
                try {
                    val key = r.historyKey
                    val result = runInterruptible(Dispatchers.IO) {
                        Checker(source).check(r, app.store.history(key), LocalDate.now(), System.currentTimeMillis())
                            .also { app.store.saveHistory(key, it.history) }
                    }
                    record(r, result.board, manual)
                    result.stopped?.let { throw it }
                    app.answers.forget(Skiplagged.SEARCH)
                    app.store.update { it.copy(strikes = 0) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: SlowDownException) {
                    pause(e, due.drop(i).map { it.id })
                    return true
                } catch (e: IOException) {
                    failed(r, "NO CONNECTION TO SKIPLAGGED")
                    if (++failures == 2) { drop(ids); return false }
                } catch (e: SourceException) {
                    failed(r, e.message ?: "CHECK FAILED")
                }
                forget(r.id)
            }
            return failures == 0
        } catch (e: CancellationException) {
            throw e
        } catch (e: RuntimeException) {
            drop(ids)   // or the app would keep trying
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
    private fun later(ids: List<String>, at: Long) {
        app.store.update { it.copy(resume = (it.resume + ids).distinct()) }
        AutoCheckJob.resume(app, at)
    }

    suspend fun resolve(name: String): String? = try {
        runInterruptible(Dispatchers.IO) { source.resolve(name) }
    } catch (e: SourceException) { message.value = e.message; null
    } catch (e: SlowDownException) { message.value = "TOO MANY REQUESTS. TYPE THE 3-LETTER CODE INSTEAD."; null
    } catch (e: IOException) { message.value = "NO CONNECTION. TYPE THE 3-LETTER CODE INSTEAD."; null }

    private fun record(r: Route, board: Board, manual: Boolean) {
        val now = board.checkedAt
        val fare = board.fare
        val before = app.store.state.value.alerted[r.id].orEmpty().filter { now - it.at < 7 * 86_400_000L }
        val v = Deals.judge(r, board)
        val news = v.deal && fare != null && Deals.isNews(fare, before, now)
        app.store.update { st ->
            if (st.settings.routes.none { it.id == r.id }) return@update st   // removed while checking
            val line = when {
                fare == null -> LogLine(now, "${r.from}>${r.to} ${board.quick?.let { "ABOUT $${it.price}, NOT CONFIRMED YET" } ?: board.error}")
                v.deal -> LogLine(now, "DEAL ${r.from}>${r.to} $${fare.price} ${shortDate(fare.departs)}${off(fare.price, v.usual)}", true, fare.link)
                else -> LogLine(now, "${r.from}>${r.to} $${fare.price} ${shortDate(fare.departs)}", false, fare.link)
            }
            st.copy(
                boards = st.boards + (r.id to board.over(st.boards[r.id])),
                alerted = if (news) st.alerted + (r.id to before + Alerted(now, "${fare!!.date}", fare.price)) else st.alerted,
            ).logged(line)
        }
        if (news && !(manual && app.visible)) app.notifyDeal(r, fare!!, v.usual)
    }

    /** Keeps the last good fare on the board and says what went wrong. */
    private fun failed(r: Route, why: String) = app.store.update { st ->
        val key = r.boardKey
        val old = st.boards[r.id]?.takeIf { it.key == key } ?: Board(key, 0)
        st.copy(boards = st.boards + (r.id to old.copy(error = why))).logged(LogLine(System.currentTimeMillis(), "${r.from}>${r.to} $why"))
    }

    private fun AppState.logged(line: LogLine) = copy(log = (listOf(line) + log).take(200))

    private companion object {
        const val MANUAL_COOLDOWN = 5 * 60_000L
    }
}
