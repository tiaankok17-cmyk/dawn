package za.tiaan.dawn

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** End of the wake window: the safety net if the listening service has stopped. */
class BackupAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent?) {
        if (SleepService.running && !SleepService.ringing) {
            c.startService(Intent(c, SleepService::class.java).setAction(SleepService.FIRE))
        } else if (!SleepService.running) {
            Notifs.channels(c)
            c.getSystemService(NotificationManager::class.java)
                .notify(Notifs.ID_ALARM, Notifs.alarm(c, true))
        }
    }
}

/** Call 2 time has come: ring a soft notification that opens the coffee call. */
class CallReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent?) {
        Notifs.channels(c)
        c.getSystemService(NotificationManager::class.java).notify(Notifs.ID_CALL, Notifs.call2(c, i?.getBooleanExtra("test", false) == true))
    }
}
