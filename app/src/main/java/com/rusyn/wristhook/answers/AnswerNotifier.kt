package com.rusyn.wristhook.answers

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import com.rusyn.wristhook.MainActivity
import com.rusyn.wristhook.R
import com.rusyn.wristhook.data.Answer

/**
 * One notification per conversation. The buzz is the channel's own, never a direct vibration, so Do Not Disturb,
 * Bedtime and Theater mode silence it like any other notification.
 */
object AnswerNotifier {

    private const val CHANNEL = "answers"
    private const val FAILURE_ID = 1

    fun allowed(context: Context) =
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun show(context: Context, answer: Answer) {
        val open = activity(context, answer.conv, MainActivity.ACTION_ANSWER)
        post(
            context, answer.conv, answer.conv.hashCode(),
            Notification.Builder(context, CHANNEL)
                .setContentTitle(answer.from)
                .setContentText(answer.short)
                .setStyle(Notification.BigTextStyle().bigText(answer.short))
                .setContentIntent(open)
                .addAction(action(context, R.string.action_reply, activity(context, answer.conv, MainActivity.ACTION_REPLY)))
                .addAction(action(context, R.string.action_play, activity(context, answer.conv, MainActivity.ACTION_PLAY))),
        )
    }

    fun showFailure(context: Context) = post(
        context, "failure", FAILURE_ID,
        Notification.Builder(context, CHANNEL)
            .setContentTitle(context.getString(R.string.answer_failed_title))
            .setContentText(context.getString(R.string.answer_failed_text)),
    )

    fun dismiss(context: Context, conv: String) =
        context.getSystemService(NotificationManager::class.java).cancel(conv, conv.hashCode())

    private fun post(context: Context, tag: String, id: Int, builder: Notification.Builder) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.channel_answers), NotificationManager.IMPORTANCE_HIGH).apply {
                enableVibration(true)
                setSound(null, null)
            }
        )
        if (!allowed(context)) return // still in the app under Answers
        manager.notify(
            tag, id,
            builder.setSmallIcon(R.drawable.ic_mic).setAutoCancel(true)
                .setVisibility(Notification.VISIBILITY_PRIVATE).setCategory(Notification.CATEGORY_MESSAGE).build(),
        )
    }

    private fun action(context: Context, label: Int, intent: PendingIntent) =
        Notification.Action.Builder(null, context.getString(label), intent).build()

    private fun activity(context: Context, conv: String, action: String): PendingIntent = PendingIntent.getActivity(
        context, (action + conv).hashCode(),
        Intent(context, MainActivity::class.java).setAction(action).putExtra(MainActivity.EXTRA_CONV, conv)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
}
