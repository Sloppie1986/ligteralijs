package nl.sloppie.assistent

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Android staat niet toe dat een app na het opstarten zelf de microfoon aanzet.
 * Daarom: na een herstart een melding "Tik om Sloppie weer te laten luisteren".
 */
class NaHerstart : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if (!Instellingen(context).actief) return
        vraagOmTeOpenen(context, "Sloppie staat nog uit", "Tik hier om Sloppie weer te laten luisteren.")
    }

    companion object {
        fun vraagOmTeOpenen(context: Context, titel: String, tekst: String) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("herstart", "Na herstart", NotificationManager.IMPORTANCE_HIGH))
        val open = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        nm.notify(
            2,
            Notification.Builder(context, "herstart")
                .setSmallIcon(R.drawable.ic_mic)
                .setContentTitle(titel)
                .setContentText(tekst)
                .setContentIntent(open)
                .setAutoCancel(true)
                .build(),
        )
        }
    }
}
