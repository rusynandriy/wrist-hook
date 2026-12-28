package com.rusyn.wristhook.answers

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import com.rusyn.wristhook.data.AnswerStore
import com.rusyn.wristhook.data.SettingsRepository
import com.rusyn.wristhook.net.TwoWay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Fetches answers with a few short looks after a note is sent, and none otherwise: no open connection, no
 * periodic job. The looks spread out (45 s, 2, 5, 15, 45 min, 2 h, 6 h) and end with the answer. Opening the app
 * also looks.
 */
object AnswerCheck {

    private const val TAG = "WristHookAnswers"
    private val oneAtATime = Mutex()

    /** Call once a two-way note is delivered. */
    fun noteSent(context: Context) {
        AnswerStore.forApp(context).noteSent(System.currentTimeMillis())
        scheduleFromAge(context)
    }

    /** Looks now. [notify] false when the app itself is showing the answers. */
    suspend fun look(context: Context, notify: Boolean): AnswerStore.News? = oneAtATime.withLock {
        val settings = SettingsRepository(context).load()
        if (!TwoWay.isTwoWay(settings.webhookUrl)) return null
        val store = AnswerStore.forApp(context)
        val inbox = TwoWay.inbox(context, settings.webhookUrl, settings.authHeader, store.load().since)
            .onFailure { Log.i(TAG, "look failed: ${it.javaClass.simpleName}") }
            .getOrNull() ?: return null
        val news = store.accept(inbox)
        Log.i(TAG, "look: ${news.answers.size} new, waiting=${inbox.waiting}, next=${inbox.nextCheckS}")
        if (inbox.nextCheckS != null) schedule(context, inbox.nextCheckS) else cancel(context)
        if (notify) {
            news.answers.sortedBy { it.seq }.forEach { AnswerNotifier.show(context, it) }
            if (news.failures > 0) AnswerNotifier.showFailure(context)
        }
        news
    }

    /** Next look by the local ladder. Set before each background look too, so a crash or a dead network can't end it. */
    fun scheduleFromAge(context: Context) {
        val since = AnswerStore.forApp(context).load().waitingSince ?: return cancel(context)
        AnswerStore.nextCheckS(System.currentTimeMillis() - since)?.let { schedule(context, it) } ?: cancel(context)
    }

    private fun schedule(context: Context, seconds: Long) {
        // Inexact on purpose: the system may group it with another wake-up. It still fires while the watch dozes.
        context.getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(
            AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + seconds * 1000, alarm(context),
        )
    }

    private fun cancel(context: Context) =
        context.getSystemService(AlarmManager::class.java).cancel(alarm(context))

    private fun alarm(context: Context) = PendingIntent.getBroadcast(
        context, 0, Intent(context, AnswerCheckReceiver::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
}

/** The alarm between two looks. */
class AnswerCheckReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val pending = goAsync()
        val awake = app.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "wristhook:answers").apply { acquire(LIMIT_MS + 5_000) }
        CoroutineScope(Dispatchers.IO).launch {
            try {
                AnswerCheck.scheduleFromAge(app)
                withTimeoutOrNull(LIMIT_MS) { AnswerCheck.look(app, notify = true) }
            } finally {
                if (awake.isHeld) awake.release()
                pending.finish()
            }
        }
    }

    private companion object {
        const val LIMIT_MS = 50_000L // under the 60 s a background broadcast may take
    }
}
