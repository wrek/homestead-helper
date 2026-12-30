package com.homesteadhelper

import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * In-app self-update (v3.68, the user's order 2026-12-28):
 * the latest build sits at a stable seat on the server —
 * an unlisted path carrying a small manifest (version
 * name, version code, SHA-256, size) and the APK itself
 * under its delivery name. The app checks the manifest
 * on launch (throttled) and from the Settings control;
 * a newer version code offers the update inside the
 * app. On his go the app downloads the build itself
 * with progress, verifies the hash against the manifest
 * BEFORE anything installs (a mismatch refuses, in
 * plain words), and hands off to the Android installer.
 *
 * What Android leaves in the user's hands, by design of
 * the platform: a sideloaded app cannot silently install
 * its own update. There is a one-time system allowance
 * ("Install unknown apps" for this app, routed to from
 * here) and then exactly one Install tap on the system
 * prompt per update. Everything before and after those
 * taps is the app's. After the install, the
 * package-replaced receiver (ResumeReceiver) restarts
 * the collection service on its own.
 */
object Updater {

    // The seat is configuration (Stage A): the
    // update lifeline moves with the install.
    private fun seat(): String = Config.updateSeat()
    private const val AUTO_CHECK_MS = 6 * 3_600_000L
    private const val CHANNEL_ID = "app-updates"

    data class Manifest(
        val versionName: String, val versionCode: Long,
        val apk: String, val sha256: String, val size: Long
    )

    sealed class Check {
        object UpToDate : Check()
        data class Available(val man: Manifest) : Check()
        data class Failed(val why: String) : Check()
    }

    private fun prefs(ctx: Context) =
        ctx.getSharedPreferences("updater", Context.MODE_PRIVATE)

    fun installedCode(ctx: Context): Long {
        val info = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        return if (Build.VERSION.SDK_INT >= 28) info.longVersionCode
        else @Suppress("DEPRECATION") info.versionCode.toLong()
    }

    private fun fetchManifest(): Manifest? {
        val conn = URL(seat() + "manifest.json")
            .openConnection() as HttpURLConnection
        conn.connectTimeout = 8000
        conn.readTimeout = 12000
        val body = conn.inputStream.bufferedReader().readText()
        val o = JSONObject(body)
        return Manifest(
            o.getString("version_name"),
            o.getLong("version_code"),
            o.getString("apk"),
            o.getString("sha256"),
            o.optLong("size", 0)
        )
    }

    /** One check, on a background thread; the callback
     *  arrives on that thread — UI callers marshal. */
    fun check(ctx: Context, cb: (Check) -> Unit) {
        Thread {
            val r = try {
                val man = fetchManifest()
                when {
                    man == null -> Check.Failed("no answer")
                    man.versionCode > installedCode(ctx) ->
                        Check.Available(man)
                    else -> Check.UpToDate
                }
            } catch (e: Exception) {
                Check.Failed(
                    "could not reach the update seat (" +
                        (e.message ?: "network") + ")"
                )
            }
            if (r is Check.Available) {
                prefs(ctx).edit()
                    .putString("avail_name", r.man.versionName)
                    .putLong("avail_code", r.man.versionCode)
                    .apply()
            }
            cb(r)
        }.start()
    }

    /** The launch check: at most once per six hours, and
     *  silent unless an update exists — then one
     *  notification, and the Settings block shows it. */
    fun maybeAutoCheck(ctx: Context) {
        val now = System.currentTimeMillis()
        if (now - prefs(ctx).getLong("last_check_ms", 0) <
            AUTO_CHECK_MS
        ) return
        prefs(ctx).edit().putLong("last_check_ms", now).apply()
        check(ctx) { r ->
            if (r is Check.Available) notifyAvailable(ctx, r.man)
        }
    }

    private fun notifyAvailable(ctx: Context, man: Manifest) {
        try {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID, "App updates",
                    NotificationManager.IMPORTANCE_DEFAULT
                )
            )
            val open = PendingIntent.getActivity(
                ctx, 41,
                Intent(ctx, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or
                    PendingIntent.FLAG_IMMUTABLE
            )
            val n = android.app.Notification.Builder(ctx, CHANNEL_ID)
                .setContentTitle(
                    "Homestead Helper ${man.versionName} is available")
                .setContentText(
                    "Open the app, then Settings, to download " +
                        "and install it.")
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
            nm.notify(42, n)
        } catch (e: Exception) {
            // The Settings block still shows the update.
        }
    }

    fun availableName(ctx: Context): String? =
        prefs(ctx).getString("avail_name", null)

    /** Download, verify, and hand off to the installer.
     *  Progress and outcomes arrive as plain status lines
     *  on the caller's thread of choice — this function
     *  marshals them to the UI thread itself. */
    fun downloadAndInstall(
        act: Activity, man: Manifest, status: (String) -> Unit
    ) {
        if (Build.VERSION.SDK_INT >= 26 &&
            !act.packageManager.canRequestPackageInstalls()
        ) {
            // The one-time allowance: route him straight
            // to this app's toggle, and say what happens
            // next in the status line.
            status(
                "One-time step: allow Homestead Helper to " +
                    "install updates, then tap Update again."
            )
            try {
                act.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + act.packageName)
                    )
                )
            } catch (e: Exception) {
                status(
                    "Open Settings > Apps > Homestead Helper " +
                        "and allow installing updates, then try again."
                )
            }
            return
        }
        Thread {
            fun say(s: String) = act.runOnUiThread { status(s) }
            try {
                val dir = File(act.cacheDir, "update")
                dir.mkdirs()
                val file = File(dir, "update.apk")
                val conn = URL(seat() + Uri.encode(man.apk, "/"))
                    .openConnection() as HttpURLConnection
                conn.connectTimeout = 10000
                conn.readTimeout = 30000
                val total = if (man.size > 0) man.size
                    else conn.contentLengthLong
                conn.inputStream.use { ins ->
                    file.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        var got = 0L
                        var lastPct = -1
                        while (true) {
                            val n = ins.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            got += n
                            if (total > 0) {
                                val pct = (got * 100 / total).toInt()
                                if (pct != lastPct && pct % 5 == 0) {
                                    lastPct = pct
                                    say("Downloading… $pct%")
                                }
                            }
                        }
                    }
                }
                say("Download complete. Checking the build…")
                val digest = MessageDigest.getInstance("SHA-256")
                file.inputStream().use { ins ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = ins.read(buf)
                        if (n < 0) break
                        digest.update(buf, 0, n)
                    }
                }
                val hex = digest.digest().joinToString("") {
                    "%02x".format(it)
                }
                if (!hex.equals(man.sha256, ignoreCase = true)) {
                    file.delete()
                    say(
                        "That download does not match the " +
                            "published build, so nothing was " +
                            "installed. Try again; if it repeats, " +
                            "tell the developer."
                    )
                    return@Thread
                }
                say("Verified. Opening the installer…")
                val uri = Uri.parse(
                    "content://com.homesteadhelper.updateprovider/update.apk"
                )
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(
                        uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                act.startActivity(intent)
            } catch (e: Exception) {
                say(
                    "The update did not download (" +
                        (e.message ?: "network") +
                        "). Nothing was installed."
                )
            }
        }.start()
    }
}

/** Serves the one downloaded update APK to the system
 *  installer under a content:// URI (framework-only —
 *  this build carries no AndroidX FileProvider). The
 *  provider is not exported; the read grant rides the
 *  install intent. */
class UpdateProvider : android.content.ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun openFile(
        uri: Uri, mode: String
    ): android.os.ParcelFileDescriptor? {
        val f = File(context!!.cacheDir, "update/update.apk")
        if (!f.exists()) return null
        return android.os.ParcelFileDescriptor.open(
            f, android.os.ParcelFileDescriptor.MODE_READ_ONLY
        )
    }

    override fun getType(uri: Uri): String =
        "application/vnd.android.package-archive"

    override fun query(
        uri: Uri, projection: Array<String>?,
        selection: String?, selectionArgs: Array<String>?,
        sortOrder: String?
    ): android.database.Cursor? = null

    override fun insert(uri: Uri, values: android.content.ContentValues?):
        Uri? = null

    override fun delete(
        uri: Uri, selection: String?,
        selectionArgs: Array<String>?
    ): Int = 0

    override fun update(
        uri: Uri, values: android.content.ContentValues?,
        selection: String?, selectionArgs: Array<String>?
    ): Int = 0
}
