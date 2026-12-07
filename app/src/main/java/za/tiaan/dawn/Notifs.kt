package za.tiaan.dawn

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import org.json.JSONObject
import java.io.File
import java.util.Calendar

object Notifs {
    const val CH_TRACK = "track"
    const val CH_ALARM = "alarm2"
    const val CH_CALL = "calls"
    const val ID_TRACK = 1
    const val ID_ALARM = 2
    const val ID_CALL = 3

    fun channels(c: Context) {
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_TRACK, "Sleep tracking", NotificationManager.IMPORTANCE_LOW)
        )
        val alarm = NotificationChannel(CH_ALARM, "Alarm", NotificationManager.IMPORTANCE_HIGH)
        alarm.setSound(null, null)
        alarm.enableVibration(false)
        nm.createNotificationChannel(alarm)
        val call = NotificationChannel(CH_CALL, "Coach calls", NotificationManager.IMPORTANCE_HIGH)
        call.setSound(
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build()
        )
        nm.createNotificationChannel(call)
    }

    private fun flags() = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

    fun mainPi(c: Context, action: String?, req: Int): PendingIntent {
        val i = Intent(c, MainActivity::class.java)
            .setAction(action ?: Intent.ACTION_MAIN)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(c, req, i, flags())
    }

    fun alarmActivityPi(c: Context, stop: Boolean, selfRing: Boolean): PendingIntent {
        val i = Intent(c, AlarmActivity::class.java)
            .putExtra("stop", stop)
            .putExtra("selfRing", selfRing)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return PendingIntent.getActivity(c, if (stop) 21 else if (selfRing) 22 else 20, i, flags())
    }

    fun tracking(c: Context, text: String): Notification =
        Notification.Builder(c, CH_TRACK)
            .setSmallIcon(R.drawable.ic_moon)
            .setContentTitle("Dawn is listening")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(mainPi(c, null, 10))
            .build()

    fun alarm(c: Context, selfRing: Boolean): Notification =
        Notification.Builder(c, CH_ALARM)
            .setSmallIcon(R.drawable.ic_moon)
            .setContentTitle("Good morning, Tiaan")
            .setContentText("Time to rise")
            .setCategory(Notification.CATEGORY_ALARM)
            .setOngoing(true)
            .setFullScreenIntent(alarmActivityPi(c, false, selfRing), true)
            .setContentIntent(alarmActivityPi(c, false, selfRing))
            .addAction(Notification.Action.Builder(null as android.graphics.drawable.Icon?, "I'm up", alarmActivityPi(c, true, false)).build())
            .build()

    fun call2(c: Context, test: Boolean = false): Notification =
        Notification.Builder(c, CH_CALL)
            .setSmallIcon(R.drawable.ic_moon)
            .setContentTitle("Call 2 · Coffee")
            .setContentText("Your coach is ready. Tap to talk through the day.")
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_CALL)
            .setContentIntent(if (test) mainPi(c, "call2test", 31) else mainPi(c, "call2", 30))
            .build()

    /** Test runs: Call 2 one minute after waking. */
    fun scheduleTestCall2(c: Context) {
        val i = Intent(c, CallReceiver::class.java).putExtra("test", true)
        exact(c, System.currentTimeMillis() + 60_000L, PendingIntent.getBroadcast(c, 41, i, flags()))
    }

    /** Schedule Call 2 after waking, from the saved settings. */
    fun scheduleCall2(c: Context) {
        val s = Store.settings(c)
        val mode = s.optString("c2mode", "after")
        val now = System.currentTimeMillis()
        val at: Long = when (mode) {
            "after" -> now + s.optInt("c2min", 30) * 60_000L
            "fixed" -> {
                val hm = s.optString("c2fixed", "07:15").split(":")
                val cal = Calendar.getInstance()
                cal.set(Calendar.HOUR_OF_DAY, hm.getOrNull(0)?.toIntOrNull() ?: 7)
                cal.set(Calendar.MINUTE, hm.getOrNull(1)?.toIntOrNull() ?: 15)
                cal.set(Calendar.SECOND, 0)
                if (cal.timeInMillis <= now) return
                cal.timeInMillis
            }
            else -> return
        }
        val pi = PendingIntent.getBroadcast(c, 40, Intent(c, CallReceiver::class.java), flags())
        exact(c, at, pi)
    }

    fun exact(c: Context, at: Long, pi: PendingIntent) {
        val am = c.getSystemService(AlarmManager::class.java)
        try {
            if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            }
        } catch (e: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        }
    }

    fun backupPi(c: Context): PendingIntent =
        PendingIntent.getBroadcast(c, 50, Intent(c, BackupAlarmReceiver::class.java), flags())

    fun setBackupAlarm(c: Context, at: Long) {
        val am = c.getSystemService(AlarmManager::class.java)
        try {
            am.setAlarmClock(AlarmManager.AlarmClockInfo(at, mainPi(c, null, 11)), backupPi(c))
        } catch (e: SecurityException) {
            exact(c, at, backupPi(c))
        }
    }

    fun cancelBackupAlarm(c: Context) {
        c.getSystemService(AlarmManager::class.java).cancel(backupPi(c))
    }
}

object Store {
    fun prefs(c: Context) = c.getSharedPreferences("dawn", Context.MODE_PRIVATE)

    fun settings(c: Context): JSONObject =
        try { JSONObject(prefs(c).getString("settings", "{}") ?: "{}") } catch (e: Exception) { JSONObject() }

    fun nightsDir(c: Context): File = File(c.filesDir, "nights").apply { mkdirs() }

    fun summariesFile(c: Context) = File(c.filesDir, "summaries.json")

    /** A short diary of what the app did, shown in Settings, to find problems. */
    fun log(c: Context, msg: String) {
        val t = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date())
        val old = prefs(c).getString("log", "") ?: ""
        val lines = (old.split("\n").filter { it.isNotBlank() } + "$t  $msg").takeLast(25)
        prefs(c).edit().putString("log", lines.joinToString("\n")).commit()
    }
}
