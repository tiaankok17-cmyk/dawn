package za.tiaan.dawn

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject

/** The app screens are one web page (assets/index.html); this hosts it and does the phone-only jobs. */
class MainActivity : Activity() {

    private lateinit var web: WebView
    @Volatile private var pendingAction: String? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.parseColor("#1C1446")
        Notifs.channels(this)
        pendingAction = intent?.action
        Store.log(this, "Dawn opened: " + (intent?.action ?: "-"))
        web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.setBackgroundColor(Color.parseColor("#1C1446"))
        web.addJavascriptInterface(Bridge(), "App")
        web.loadUrl("file:///android_asset/index.html")
        setContentView(web)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val a = intent.action ?: return
        if (a in setOf("wake", "call2", "testwake", "call2test")) {
            pendingAction = a
            web.evaluateJavascript("window.onLaunch && window.onLaunch()", null)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        web.evaluateJavascript("window.goBack ? window.goBack() : false") { r ->
            if (r != "true") @Suppress("DEPRECATION") super.onBackPressed()
        }
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, perms, results)
        val ok = hasMic()
        web.evaluateJavascript("window.onPermission && window.onPermission($ok)", null)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(req, res, data)
        if (req != 9 || res != RESULT_OK) return
        val uri = data?.data ?: return
        try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
        var name = "Your sound"
        try {
            contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) name = it.getString(0) ?: name
            }
        } catch (_: Exception) {}
        Store.prefs(this).edit().putString("alarmUri", uri.toString()).putString("alarmName", name).apply()
        web.evaluateJavascript("window.render && window.render()", null)
    }

    private fun hasMic() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun openClaude(text: String) {
        val cm = getSystemService(ClipboardManager::class.java)
        cm.setPrimaryClip(ClipData.newPlainText("Dawn", text))
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
            setPackage("com.anthropic.claude")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            if (send.resolveActivity(packageManager) != null) {
                Store.log(this, "Opening Claude app")
                startActivity(send)
            } else {
                // Claude app not found as a share target: let Android show the share sheet so Claude can be picked.
                Store.log(this, "Claude app not found, showing share sheet")
                val any = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                startActivity(Intent.createChooser(any, "Open in Claude").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        } catch (e: Exception) {
            Store.log(this, "Could not open Claude: " + e.javaClass.simpleName)
            val url = "https://claude.ai/new?q=" + Uri.encode(text)
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: Exception) {
                Toast.makeText(this, "Copied. Paste it into Claude.", Toast.LENGTH_LONG).show()
            }
        }
    }

    inner class Bridge {
        @JavascriptInterface fun getSettings(): String = Store.prefs(this@MainActivity).getString("settings", "{}") ?: "{}"

        @JavascriptInterface fun saveSettings(json: String) {
            Store.prefs(this@MainActivity).edit().putString("settings", json).apply()
        }

        @JavascriptInterface fun launchAction(): String {
            val a = pendingAction
            pendingAction = null
            return if (a != null && a in setOf("wake", "call2", "testwake", "call2test")) a else ""
        }

        @JavascriptInterface fun isSleeping(): Boolean = SleepService.running

        @JavascriptInterface fun startSleep(start: String, end: String): String = begin(start.toLong(), end.toLong(), false)

        /** 10-minute nap test: really listens, alarm window from minute 7 to 10. */
        @JavascriptInterface fun napTest(): String {
            val now = System.currentTimeMillis()
            return begin(now + 7 * 60_000L, now + 10 * 60_000L, true)
        }

        /** Test my morning: ring now, then the sample report, Call 1, and Call 2 a minute later. */
        @JavascriptInterface fun testMorning() {
            runOnUiThread {
                startActivity(Intent(this@MainActivity, AlarmActivity::class.java).putExtra("selfRing", true).putExtra("test", true))
            }
        }

        @JavascriptInterface fun getLog(): String = Store.prefs(this@MainActivity).getString("log", "") ?: ""

        @JavascriptInterface fun note(msg: String) { Store.log(this@MainActivity, msg) }

        @JavascriptInterface fun appVersion(): String = Updater.currentName(this@MainActivity)

        @JavascriptInterface fun checkUpdate() {
            Thread {
                val o = Updater.check(this@MainActivity)
                val cur = Updater.current(this@MainActivity)
                val info = org.json.JSONObject().put("current", cur).put("ok", o != null)
                if (o != null) info.put("latest", o.getLong("latest")).put("name", o.getString("name"))
                    .put("available", o.getLong("latest") > cur)
                js("window.onUpdate && window.onUpdate(" + info.toString() + ")")
            }.start()
        }

        @JavascriptInterface fun installUpdate() {
            if (!packageManager.canRequestPackageInstalls()) {
                runOnUiThread {
                    startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
                }
                status("allow")
                return
            }
            Thread {
                val o = Updater.check(this@MainActivity)
                if (o == null) { status("offline"); return@Thread }
                try {
                    val f = Updater.download(this@MainActivity, o.getString("url")) { p -> status("down:$p") }
                    status("install")
                    Updater.install(this@MainActivity, f)
                } catch (e: Exception) {
                    Store.log(this@MainActivity, "Update download failed: " + e.javaClass.simpleName + " " + (e.message ?: "").take(80))
                    status("failed")
                }
            }.start()
        }

        private fun status(s: String) = js("window.onUpdateStatus && window.onUpdateStatus('" + s + "')")

        private fun js(code: String) = runOnUiThread { web.evaluateJavascript(code, null) }

        private fun begin(start: Long, end: Long, test: Boolean): String {
            if (!hasMic()) {
                runOnUiThread {
                    val want = mutableListOf(Manifest.permission.RECORD_AUDIO)
                    if (Build.VERSION.SDK_INT >= 33) want.add(Manifest.permission.POST_NOTIFICATIONS)
                    requestPermissions(want.toTypedArray(), 7)
                }
                return "permission"
            }
            if (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                runOnUiThread { requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 8) }
            }
            val i = Intent(this@MainActivity, SleepService::class.java)
                .setAction(SleepService.START)
                .putExtra("start", start)
                .putExtra("end", end)
                .putExtra("test", test)
            startForegroundService(i)
            return "ok"
        }

        @JavascriptInterface fun cancelSleep() {
            if (SleepService.running) {
                startService(Intent(this@MainActivity, SleepService::class.java).setAction(SleepService.CANCEL))
            }
        }

        @JavascriptInterface fun listNights(): String {
            val files = Store.nightsDir(this@MainActivity).listFiles()?.map { it.name }?.sortedDescending() ?: emptyList()
            return JSONArray(files.take(90)).toString()
        }

        @JavascriptInterface fun readNight(name: String): String {
            if (!name.matches(Regex("^[0-9]+\\.jsonl$"))) return ""
            val f = java.io.File(Store.nightsDir(this@MainActivity), name)
            return if (f.exists()) f.readText() else ""
        }

        @JavascriptInterface fun getSummaries(): String {
            val f = Store.summariesFile(this@MainActivity)
            return if (f.exists()) f.readText() else "{}"
        }

        @JavascriptInterface fun saveSummaries(json: String) {
            try { JSONObject(json); Store.summariesFile(this@MainActivity).writeText(json) } catch (_: Exception) {}
        }

        @JavascriptInterface fun openClaude(text: String) { runOnUiThread { this@MainActivity.openClaude(text) } }

        @JavascriptInterface fun batteryOk(): Boolean =
            getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)

        @SuppressLint("BatteryLife")
        @JavascriptInterface fun fixBattery() {
            runOnUiThread {
                try {
                    startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
                } catch (_: Exception) {
                    startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                }
            }
        }

        @JavascriptInterface fun soundName(): String = Store.prefs(this@MainActivity).getString("alarmName", "") ?: ""

        @JavascriptInterface fun pickSound() {
            runOnUiThread {
                val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("audio/*")
                @Suppress("DEPRECATION") startActivityForResult(i, 9)
            }
        }

        @JavascriptInterface fun resetSound() {
            Store.prefs(this@MainActivity).edit().remove("alarmUri").remove("alarmName").apply()
        }

        @JavascriptInterface fun testAlarm() {
            runOnUiThread {
                startActivity(Intent(this@MainActivity, AlarmActivity::class.java).putExtra("selfRing", true).putExtra("test", true))
            }
        }
    }
}
