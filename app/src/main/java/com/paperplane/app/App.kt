package com.paperplane.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.AtomicFile
import android.util.Log
import androidx.core.app.NotificationCompat
import com.paperplane.app.core.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.io.FileNotFoundException

const val CHANNEL_DEALS = "deals"
const val CHANNEL_WORK = "work"

val Context.app get() = applicationContext as App

class App : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    lateinit var store: Store
    lateinit var runner: Runner
    /** While the app is on screen the board shows a deal, so a manual check needs no notification. */
    var visible = false

    override fun onCreate() {
        super.onCreate()
        store = Store(filesDir)
        runner = Runner(this)
        getSystemService(NotificationManager::class.java).createNotificationChannels(listOf(
            NotificationChannel(CHANNEL_DEALS, "Flight deals", NotificationManager.IMPORTANCE_HIGH),
            NotificationChannel(CHANNEL_WORK, "Check in progress", NotificationManager.IMPORTANCE_LOW),
        ))
        AutoCheckJob.schedule(this)
    }

    fun notifyDeal(home: String, code: String, fare: Fare, usual: Int?) {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val link = PendingIntent.getActivity(this, code.hashCode(), browse(fare.link), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val google = PendingIntent.getActivity(this, "$code-google".hashCode(), browse(googleFlights(home, code, fare)), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val lines = listOfNotNull(
            usual?.takeIf { it > fare.price }?.let { "Usually about $$it" },
            fare.returns?.let { "Back ${shortDate(it)}" },
            describe(fare), fare.airlines,
        )
        val n = NotificationCompat.Builder(this, CHANNEL_DEALS)
            .setSmallIcon(R.drawable.ic_notify)
            .setColor(getColor(R.color.bg))
            .setContentTitle("$home > $code  $${fare.price}  ${shortDate(fare.departs)}")
            .setContentText(lines.first())
            .setStyle(NotificationCompat.BigTextStyle().bigText(lines.joinToString("\n")))
            .setContentIntent(open).setAutoCancel(true)
            .addAction(0, "Skiplagged", link)
            .addAction(0, "Google Flights", google)
            .build()
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.areNotificationsEnabled()) manager.notify(code, 1, n)
    }
}

fun browse(link: String) = Intent(Intent.ACTION_VIEW, Uri.parse(link)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

/** Settings, board and log in one file, price history in one file per route. */
class Store(private val dir: File) {
    private val file = AtomicFile(File(dir, "state.json"))
    private val flow = MutableStateFlow(load())
    val state: StateFlow<AppState> get() = flow

    private fun load(): AppState = try { Json.read(file.readFully().toString(Charsets.UTF_8)) } catch (e: FileNotFoundException) { AppState() } catch (e: Exception) {
        Log.e("Store", "Unreadable state, starting fresh", e)
        file.baseFile.renameTo(File(dir, "state.broken.json"))
        AppState()
    }

    @Synchronized fun update(change: (AppState) -> AppState) {
        val next = change(flow.value)
        if (next == flow.value) return
        flow.value = next
        file.save(Json.write(next))
    }

    fun history(key: String): History = try { History.read(historyFile(key).readFully().toString(Charsets.UTF_8)) } catch (e: FileNotFoundException) { History() } catch (e: Exception) {
        Log.e("Store", "Unreadable history for $key", e)
        History()
    }

    fun saveHistory(key: String, h: History) = historyFile(key).save(h.write())

    private fun historyFile(key: String) = AtomicFile(File(dir, "history-$key.json"))

    private fun AtomicFile.save(text: String) {
        val out = startWrite()
        try { out.write(text.toByteArray()); finishWrite(out) } catch (e: Exception) { failWrite(out); throw e }
    }
}
