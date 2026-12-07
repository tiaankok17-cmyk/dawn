package za.tiaan.dawn

import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import org.json.JSONObject
import java.io.File
import java.io.FileWriter
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Listens through the night. Nothing is recorded as audio: every 250 ms the
 * loudness is measured, and every 30 s one line of numbers is written
 * (loudness, loud moments, movement, breathing rhythm). In the wake window
 * it rings when you are moving (light sleep), or at the end of the window.
 */
class SleepService : Service(), SensorEventListener {

    companion object {
        const val START = "start"
        const val FIRE = "fire"
        const val STOP_ALARM = "stop_alarm"
        const val CANCEL = "cancel"
        @Volatile var running = false
        @Volatile var ringing = false

        /** Plays your own chosen sound if set, otherwise the phone's alarm sound. */
        fun startRinging(c: Context): MediaPlayer? {
            val custom = Store.prefs(c).getString("alarmUri", null)?.let { android.net.Uri.parse(it) }
            val fallback = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            for (uri in listOfNotNull(custom, fallback)) {
                try {
                    return MediaPlayer().apply {
                        setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_ALARM)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                                .build()
                        )
                        setDataSource(c, uri)
                        isLooping = true
                        setVolume(0.08f, 0.08f)
                        prepare()
                        start()
                    }
                } catch (e: Exception) { }
            }
            return null
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val lock = Any()
    private var wake: PowerManager.WakeLock? = null
    private var sensors: SensorManager? = null
    @Volatile private var recording = false

    private var startMs = 0L
    private var endMs = 0L
    private var test = false
    private var writer: FileWriter? = null

    // Per-epoch (30 s) accumulators, guarded by lock
    private val frames = ArrayList<Double>()
    private var loud = 0
    private val envelope = ArrayDeque<Double>()     // last 60 s of 250 ms loudness values
    private val medians = ArrayDeque<Double>()      // recent epoch medians, for the quiet baseline
    @Volatile private var movement = 0.0
    private var lastMag = -1.0
    private val movHistory = ArrayList<Double>()

    private var player: MediaPlayer? = null
    private var volume = 0.08f

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            START -> {
                startMs = intent.getLongExtra("start", 0L)
                endMs = intent.getLongExtra("end", 0L)
                test = intent.getBooleanExtra("test", false)
                begin()
            }
            FIRE -> fire()
            STOP_ALARM -> finish(true)
            CANCEL -> finish(false)
            else -> if (!running) stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun hm(ms: Long): String =
        java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(ms))

    private fun begin() {
        if (running) return
        Notifs.channels(this)
        val n = Notifs.tracking(this, "Wake window ${hm(startMs)}–${hm(endMs)}")
        if (Build.VERSION.SDK_INT >= 30) {
            startForeground(Notifs.ID_TRACK, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(Notifs.ID_TRACK, n)
        }
        running = true
        wake = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "dawn:sleep")
            .apply { acquire(14 * 60 * 60 * 1000L) }

        val now = System.currentTimeMillis()
        val file = File(Store.nightsDir(this), "$now.jsonl")
        writer = FileWriter(file, true)
        write(JSONObject().put("type", "start").put("t", now).put("ws", startMs).put("we", endMs).put("test", test))

        sensors = getSystemService(SensorManager::class.java)
        sensors?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
            sensors?.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL)
        }
        recording = true
        Thread { listen() }.apply { name = "dawn-audio"; start() }
        Notifs.setBackupAlarm(this, endMs)
        main.postDelayed(tick, 30_000L)
    }

    private fun listen() {
        val rate = 16_000
        val frame = 4_000 // 250 ms
        val minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = try {
            AudioRecord(MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, max(minBuf, frame * 4))
        } catch (e: SecurityException) { return }
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); return }
        rec.startRecording()
        val buf = ShortArray(frame)
        while (recording) {
            var got = 0
            while (got < frame && recording) {
                val r = rec.read(buf, got, frame - got)
                if (r <= 0) break
                got += r
            }
            if (got <= 0) { Thread.sleep(50); continue }
            var sum = 0.0
            for (i in 0 until got) { val v = buf[i].toDouble(); sum += v * v }
            val db = 20.0 * log10(sqrt(sum / got) + 1.0)
            synchronized(lock) {
                frames.add(db)
                envelope.addLast(db)
                if (envelope.size > 240) envelope.removeFirst()
                if (db > baseline() + 12.0) loud++
            }
        }
        try { rec.stop() } catch (_: Exception) {}
        rec.release()
    }

    private fun baseline(): Double {
        if (medians.isNotEmpty()) return medians.min()
        if (frames.size < 8) return 40.0
        return frames.sorted()[frames.size / 4]
    }

    /** Breathing rhythm from the last minute of loudness: best repeat between 2 and 8 seconds. */
    private fun breathing(e: List<Double>): Pair<Double, Double> {
        if (e.size < 120) return Pair(0.0, 0.0)
        val mean = e.average()
        val x = e.map { it - mean }
        val v0 = x.sumOf { it * it }
        if (v0 < 1e-6) return Pair(0.0, 0.0)
        var bestR = 0.0
        var bestLag = 0
        for (lag in 8..32) {
            var s = 0.0
            for (i in 0 until x.size - lag) s += x[i] * x[i + lag]
            val r = s / v0
            if (r > bestR) { bestR = r; bestLag = lag }
        }
        if (bestLag == 0) return Pair(0.0, 0.0)
        return Pair(60.0 / (bestLag * 0.25), bestR)
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!recording) return
            epoch()
            main.postDelayed(this, 30_000L)
        }
    }

    private fun r(x: Double, d: Int = 1): Double {
        var p = 1.0; repeat(d) { p *= 10 }
        return Math.round(x * p) / p
    }

    private fun epoch() {
        val now = System.currentTimeMillis()
        val med: Double; val peak: Double; val nLoud: Int; val br: Pair<Double, Double>
        synchronized(lock) {
            val sorted = frames.sorted()
            med = if (sorted.isEmpty()) 0.0 else sorted[sorted.size / 2]
            peak = sorted.lastOrNull() ?: 0.0
            nLoud = loud
            br = breathing(envelope.toList())
            frames.clear(); loud = 0
            if (med > 0) { medians.addLast(med); if (medians.size > 40) medians.removeFirst() }
        }
        val mov = movement
        movement = 0.0
        movHistory.add(mov)
        write(JSONObject().put("t", now).put("db", r(med)).put("pk", r(peak)).put("loud", nLoud)
            .put("mov", r(mov, 2)).put("br", r(br.first)).put("reg", r(br.second, 2)))
        smartAlarm(now)
    }

    /** Ring when you stir inside the window (light sleep), or at the end of it. */
    private fun smartAlarm(now: Long) {
        if (ringing) return
        if (now >= endMs) { fire(); return }
        if (now < startMs || movHistory.size < (if (test) 6 else 20)) return
        val sorted = movHistory.sorted()
        val typical = sorted[sorted.size / 2]
        val threshold = max(typical * 2.5, typical + 1.0)
        val last2 = movHistory.takeLast(2)
        if (last2.size == 2 && last2.all { it > threshold }) fire()
    }

    override fun onSensorChanged(e: SensorEvent) {
        val m = sqrt(e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2]).toDouble()
        if (lastMag >= 0) {
            val d = abs(m - lastMag)
            if (d > 0.04) movement += d
        }
        lastMag = m
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun write(o: JSONObject) {
        try { writer?.apply { write(o.toString()); write("\n"); flush() } } catch (_: Exception) {}
    }

    private fun stopListening() {
        recording = false
        main.removeCallbacks(tick)
        sensors?.unregisterListener(this)
    }

    private fun fire() {
        if (ringing || !running) return
        ringing = true
        write(JSONObject().put("type", "wake").put("t", System.currentTimeMillis()))
        stopListening()
        Notifs.cancelBackupAlarm(this)
        player = startRinging(this)
        volume = 0.08f
        main.postDelayed(rampUp, 4_000L)
        getSystemService(NotificationManager::class.java).notify(Notifs.ID_ALARM, Notifs.alarm(this, false))
        try {
            startActivity(Intent(this, AlarmActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {}
    }

    private val rampUp = object : Runnable {
        override fun run() {
            if (!ringing) return
            volume = min(1f, volume + 0.06f)
            try { player?.setVolume(volume, volume) } catch (_: Exception) {}
            if (volume >= 0.6f) vibrate()
            if (volume < 1f) main.postDelayed(this, 4_000L)
        }
    }

    private fun vibrate() {
        val v = getSystemService(Vibrator::class.java) ?: return
        v.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 600, 900), 0))
    }

    private fun finish(woke: Boolean) {
        stopListening()
        main.removeCallbacks(rampUp)
        try { player?.stop() } catch (_: Exception) {}
        player?.release(); player = null
        getSystemService(Vibrator::class.java)?.cancel()
        if (!ringing && running) {
            write(JSONObject().put("type", if (woke) "wake" else "cancel").put("t", System.currentTimeMillis()))
        }
        write(JSONObject().put("type", "end").put("t", System.currentTimeMillis()))
        try { writer?.close() } catch (_: Exception) {}
        writer = null
        Notifs.cancelBackupAlarm(this)
        getSystemService(NotificationManager::class.java).cancel(Notifs.ID_ALARM)
        if (woke) { if (test) Notifs.scheduleTestCall2(this) else Notifs.scheduleCall2(this) }
        ringing = false
        running = false
        try { wake?.release() } catch (_: Exception) {}
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (running) finish(false)
        super.onDestroy()
    }
}
