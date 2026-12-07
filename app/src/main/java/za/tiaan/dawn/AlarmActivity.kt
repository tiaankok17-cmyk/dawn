package za.tiaan.dawn

import android.app.Activity
import android.app.NotificationManager
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.MediaPlayer
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Full-screen sunrise wake-up screen with one button: I'm up. */
class AlarmActivity : Activity() {

    private var ownPlayer: MediaPlayer? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor = Color.parseColor("#FBEEE2")

        if (intent.getBooleanExtra("stop", false)) { imUp(); return }
        if (!SleepService.ringing) ownPlayer = SleepService.startRinging(this)?.also { it.setVolume(0.7f, 0.7f) }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(64, 64, 64, 64)
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.parseColor("#FBEEE2"), Color.parseColor("#FCDCC4"),
                    Color.parseColor("#F7B994"), Color.parseColor("#5D66B8"))
            )
        }
        val navy = Color.parseColor("#1D2357")
        root.addView(TextView(this).apply {
            text = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
            textSize = 72f; setTextColor(navy); typeface = Typeface.SERIF; gravity = Gravity.CENTER
        })
        root.addView(TextView(this).apply {
            text = "Good morning, Tiaan"
            textSize = 26f; setTextColor(navy); typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
            gravity = Gravity.CENTER; setPadding(0, 16, 0, 8)
        })
        root.addView(TextView(this).apply {
            text = "His mercies are new every morning."
            textSize = 17f; setTextColor(Color.parseColor("#3B4175"))
            typeface = Typeface.create(Typeface.SERIF, Typeface.ITALIC); gravity = Gravity.CENTER
            setPadding(0, 0, 0, 96)
        })
        root.addView(Button(this).apply {
            text = "I'm up"
            textSize = 20f; isAllCaps = false; setTextColor(navy)
            background = GradientDrawable().apply { cornerRadius = 100f; setColor(Color.parseColor("#F6C177")) }
            setPadding(0, 40, 0, 40)
            setOnClickListener { imUp() }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        setContentView(root)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra("stop", false)) imUp()
    }

    private fun imUp() {
        try { ownPlayer?.stop() } catch (_: Exception) {}
        ownPlayer?.release(); ownPlayer = null
        getSystemService(NotificationManager::class.java).cancel(Notifs.ID_ALARM)
        Store.log(this, "I'm up tapped" + if (intent.getBooleanExtra("test", false)) " (test)" else "")
        if (intent.getBooleanExtra("test", false)) {
            // "Test my morning": no real night; show the sample report and ring Call 2 in a minute.
            Notifs.scheduleTestCall2(this)
            startActivity(
                Intent(this, MainActivity::class.java).setAction("testwake")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            )
            finish(); return
        }
        startService(Intent(this, SleepService::class.java).setAction(SleepService.STOP_ALARM))
        startActivity(
            Intent(this, MainActivity::class.java).setAction("wake")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        )
        finish()
    }

    override fun onDestroy() {
        try { ownPlayer?.stop() } catch (_: Exception) {}
        ownPlayer?.release()
        super.onDestroy()
    }
}
