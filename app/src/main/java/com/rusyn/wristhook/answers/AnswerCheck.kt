package com.rusyn.wristhook.answers

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.rusyn.wristhook.data.AnswerStore
import com.rusyn.wristhook.data.SettingsRepository
import com.rusyn.wristhook.net.TwoWay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Fetches answers with a few short looks after a note is sent, and none otherwise: no open connection, no
 * periodic job. Two looks (8 s, 20 s) ride on the radio the upload just woke; then they spread out (45 s, 2, 5,
 * 15, 45 min, 2 h, 6 h) and end with the answer. Opening the app also looks.
 */
object AnswerCheck {

    private const val TAG = "WristHookAnswers"
    private val oneAtATime = Mutex()

    /** News that arrived while the app was open. A card over the recording screen would catch his "tap to stop". */
    private val held = mutableListOf<AnswerStore.News>()
    private var appOpen = false

    fun setAppOpen(context: Context, open: Boolean) = synchronized(held) {
        appOpen = open
        if (!open) {
            held.forEach { post(context, it) }
            held.clear()
        }
    }

    /** He is looking at this conversation's answer; don't buzz for it later. */
    fun seen(conv: String) = synchronized(held) {
        held.replaceAll { it.copy(answers = it.answers.filterNot { a -> a.conv == conv }) }
    }

    private fun post(context: Context, news: AnswerStore.News) {
        news.answers.sortedBy { it.seq }.forEach { AnswerNotifier.show(context, it) }
        if (news.failures > 0) AnswerNotifier.showFailure(context)
    }

    /** Call once a two-way note is delivered. */
    fun noteSent(context: Context) {
        AnswerStore.forApp(context).noteSent(System.currentTimeMillis())
        scheduleFromAge(context)
        WorkManager.getInstance(context).enqueueUniqueWork(
            "wristhook-early-looks", ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<EarlyLooks>()
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST).build(),
        )
    }

    /** Looks now, and buzzes for what is new once the app is closed. */
    suspend fun look(context: Context): AnswerStore.News? = oneAtATime.withLock {
        val settings = SettingsRepository(context).load()
        if (!TwoWay.isTwoWay(settings.webhookUrl)) return null
        val store = AnswerStore.forApp(context)
        val inbox = TwoWay.inbox(context, settings.webhookUrl, settings.authHeader, store.load().since)
            .onFailure { Log.i(TAG, "look failed: ${it.javaClass.simpleName}") }
            .getOrNull() ?: return null
        val news = store.accept(inbox)
        Log.i(TAG, "look: ${news.answers.size} new, waiting=${inbox.waiting}, next=${inbox.nextCheckS}")
        if (inbox.nextCheckS != null) schedule(context, inbox.nextCheckS) else cancel(context)
        synchronized(held) { if (appOpen) held += news else post(context, news) }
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

/** The two looks right after sending. A job, because a closed app is frozen within seconds. */
class EarlyLooks(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        for (wait in longArrayOf(8_000, 12_000)) {
            delay(wait)
            if (AnswerStore.forApp(applicationContext).load().waitingSince == null) break
            AnswerCheck.look(applicationContext)
        }
        return Result.success()
    }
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
                // A dozing watch opens the network for this alarm for about 10 s, but a moment after it fires.
                withTimeoutOrNull(LIMIT_MS) {
                    for (wait in longArrayOf(0, 1_000, 2_000, 3_000)) {
                        delay(wait)
                        if (AnswerCheck.look(app) != null) break
                    }
                }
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
