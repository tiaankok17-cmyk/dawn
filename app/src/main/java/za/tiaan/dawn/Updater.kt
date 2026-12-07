package za.tiaan.dawn

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Checks GitHub for a newer Dawn and installs it over the current one. */
object Updater {
    private const val LATEST = "https://api.github.com/repos/tiaankok17-cmyk/dawn/releases/tags/latest"

    fun current(c: Context): Long {
        val info = c.packageManager.getPackageInfo(c.packageName, 0)
        return if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
    }

    fun currentName(c: Context): String = c.packageManager.getPackageInfo(c.packageName, 0).versionName ?: ""

    /** {latest, name, url} or null when GitHub can't be reached. */
    fun check(c: Context): JSONObject? {
        val conn = URL(LATEST).openConnection() as HttpURLConnection
        return try {
            conn.connectTimeout = 10_000
            conn.readTimeout = 10_000
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.setRequestProperty("User-Agent", "Dawn")
            if (conn.responseCode != 200) { Store.log(c, "Update check: GitHub answered " + conn.responseCode); return null }
            val o = JSONObject(conn.inputStream.bufferedReader().readText())
            val vc = Regex("versionCode=(\\d+)").find(o.optString("body"))?.groupValues?.get(1)?.toLong() ?: return null
            val assets = o.optJSONArray("assets") ?: return null
            var url = ""
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (a.optString("name") == "Dawn.apk") url = a.optString("browser_download_url")
            }
            if (url.isEmpty()) return null
            JSONObject().put("latest", vc).put("name", o.optString("name")).put("url", url)
        } catch (e: Exception) {
            Store.log(c, "Update check failed: " + e.javaClass.simpleName + " " + (e.message ?: "").take(80))
            null
        } finally {
            conn.disconnect()
        }
    }

    fun download(c: Context, url: String, progress: (Int) -> Unit): File {
        val out = File(c.cacheDir, "update.apk")
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", "Dawn")
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        try {
            val total = conn.contentLengthLong
            conn.inputStream.use { input ->
                out.outputStream().use { o ->
                    val buf = ByteArray(32 * 1024)
                    var done = 0L
                    var last = -1
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        o.write(buf, 0, n)
                        done += n
                        if (total > 0) {
                            val p = (done * 100 / total).toInt()
                            if (p != last) { last = p; progress(p) }
                        }
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
        return out
    }

    fun install(c: Context, apk: File) {
        val installer = c.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            apk.inputStream().use { input ->
                session.openWrite("dawn.apk", 0, apk.length()).use { out ->
                    input.copyTo(out)
                    session.fsync(out)
                }
            }
            val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                        else PendingIntent.FLAG_UPDATE_CURRENT
            val pi = PendingIntent.getBroadcast(c, 60, Intent(c, UpdateReceiver::class.java), flags)
            session.commit(pi.intentSender)
        }
    }
}

/** Android asks the person to confirm the install; this shows that screen. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.getIntExtra(PackageInstaller.EXTRA_STATUS, -999) == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            @Suppress("DEPRECATION")
            val confirm = i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
            confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            c.startActivity(confirm)
        }
    }
}
