package com.homesteadhelper

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import org.json.JSONObject
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** The home-screen widget (v3.62, the user's order 2026-12-25):
 *  bank voltage, cabin temperature, heater status, on one
 *  glanceable face. The readings come from the same local
 *  seats the app's own faces read — the Victron history,
 *  the TP357S cabin entry (the truth sensor), and the
 *  freshest heater read (this phone's GATT read or the
 *  house feed's, whichever is newer). House law applies
 *  as on every surface: a reading older than ten minutes
 *  carries its age on its own line, and the footer flags
 *  the face STALE rather than letting it pose as current.
 *  The collection service pushes a fresh render each cycle
 *  (throttled); the system's own half-hour update is the
 *  backstop for when the service is asleep. */
class HeaterWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(
        ctx: Context, mgr: AppWidgetManager, ids: IntArray
    ) {
        WidgetUpdater.render(ctx, mgr, ids)
    }
}

object WidgetUpdater {
    private var lastPushMs = 0L
    private val isoFmt: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")
    private val clockFmt: DateTimeFormatter =
        DateTimeFormatter.ofPattern("h:mm a")

    /** Called from the collection cycle: push at most
     *  every 45 seconds, and only when a widget exists. */
    fun maybeUpdate(ctx: Context, store: Store) {
        val now = System.currentTimeMillis()
        if (now - lastPushMs < 45_000L) return
        lastPushMs = now
        try {
            val mgr = AppWidgetManager.getInstance(ctx)
            val ids = mgr.getAppWidgetIds(
                ComponentName(ctx, HeaterWidgetProvider::class.java)
            )
            if (ids.isNotEmpty()) render(ctx, mgr, ids, store)
        } catch (e: Exception) {
            // A widget failure never touches collection.
        }
    }

    fun render(
        ctx: Context, mgr: AppWidgetManager, ids: IntArray,
        store: Store = Store(ctx)
    ) {
        val pkg = ctx.packageName
        val layoutId = ctx.resources.getIdentifier(
            "widget_homestead", "layout", pkg
        )
        if (layoutId == 0) return
        fun id(name: String) =
            ctx.resources.getIdentifier(name, "id", pkg)
        val now = System.currentTimeMillis()

        // Bank voltage: the last history entry is the
        // freshest home-bank read this phone holds.
        var voltsText = "— V"
        var voltsAgeMs = -1L
        val last = store.history().lastOrNull()
        if (last != null) {
            voltsText = "%.1f V".format(last.second)
            try {
                val ms = LocalDateTime.parse(last.first, isoFmt)
                    .atZone(ZoneId.systemDefault())
                    .toInstant().toEpochMilli()
                voltsAgeMs = now - ms
            } catch (e: Exception) {
                // Unparseable stamp; the value stands
                // without an age.
            }
        }

        // Cabin temperature: the TP357S cabin entry, the
        // truth sensor the loop runs on.
        var cabinText = "Cabin —"
        var cabinAgeMs = -1L
        val cabinE = store.tempProLatest()
            .optJSONObject(Config.cabinMac())
        if (cabinE != null) {
            val f = cabinE.optDouble("temp_f", Double.NaN)
            val t = cabinE.optLong("t", 0)
            if (!f.isNaN()) {
                cabinText = "Cabin %.0f °F".format(f)
                if (t > 0) cabinAgeMs = now - t
            }
        }

        // Heater: the fresher of this phone's own GATT
        // read and the house feed's view.
        var heaterText = "Heater —"
        var heaterAgeMs = -1L
        var gState: String? = null
        var gMode = ""
        var gSet = -1
        val gMs = store.heaterGattLatestMs()
        val gRaw = store.heaterGattLatest()
        if (gRaw != null) {
            try {
                val o = JSONObject(gRaw)
                gState = o.optString("state", "")
                gMode = o.optString("mode", "")
                gSet = o.optInt("setpoint", -1)
            } catch (e: Exception) {
                // Unreadable saved read; the feed stands.
            }
        }
        val fMs = store.heaterFeedMs()
        val useFeed = fMs > gMs
        val hState = if (useFeed) store.heaterFeedState() else gState
        val hMode = if (useFeed) (store.heaterFeedMode() ?: "") else gMode
        val hSet = if (useFeed) store.heaterFeedSetpoint() else gSet
        val hMs = if (useFeed) fMs else gMs
        if (hState != null) {
            heaterText = when {
                hState.startsWith("heating") ->
                    "Heater ON" + if (hMode == "level" && hSet in 1..10)
                        " · Level $hSet" else ""
                hState.startsWith("turning") -> "Heater turning off"
                hState.startsWith("error") -> "Heater fault"
                else -> "Heater OFF"
            }
            if (hMs > 0) heaterAgeMs = now - hMs
        }

        fun aged(text: String, ageMs: Long): String =
            if (ageMs > 600_000L) {
                text + " · ${ageMs / 60000} min old"
            } else {
                text
            }

        val views = RemoteViews(pkg, layoutId)
        views.setTextViewText(id("w_volts"), aged(voltsText, voltsAgeMs))
        views.setTextViewText(id("w_cabin"), aged(cabinText, cabinAgeMs))
        views.setTextViewText(id("w_heater"), aged(heaterText, heaterAgeMs))

        val ages = listOf(voltsAgeMs, cabinAgeMs, heaterAgeMs)
            .filter { it >= 0 }
        val clock = LocalDateTime.now().format(clockFmt)
        // Day/night mode (v3.64): the served policy seat
        // carries the mode the server computed; the footer
        // names it, so the band's shape is never a
        // surprise on the home screen.
        var modeTag = ""
        val polRaw = store.policyCurrent() ?: store.policyPending()
        if (polRaw != null) {
            try {
                modeTag = when (
                    JSONObject(polRaw).optString("mode", "")
                ) {
                    "night" -> " · Night mode"
                    "day" -> " · Day mode"
                    "off" -> " · No band in force"
                    else -> ""
                }
            } catch (e: Exception) {
                // Unreadable seat; no tag.
            }
        }
        val footer: String
        val footerColor: Int
        when {
            ages.isEmpty() -> {
                footer = "No readings yet"
                footerColor = 0xFF9FB3C8.toInt()
            }
            ages.max() > 600_000L -> {
                footer = "STALE · oldest reading " +
                    "${ages.max() / 60000} min old · $clock" + modeTag
                footerColor = 0xFFFFB300.toInt()
            }
            else -> {
                footer = "Readings current · $clock" + modeTag
                footerColor = 0xFF9FB3C8.toInt()
            }
        }
        views.setTextViewText(id("w_age"), footer)
        views.setTextColor(id("w_age"), footerColor)
        // The mode's icon beside the footer (v3.66): sun
        // for day, moon for night, nothing when no mode
        // is served — the same iconography as the app.
        val iconRes = when {
            modeTag.contains("Night") -> ctx.resources
                .getIdentifier("ic_moon", "drawable", pkg)
            modeTag.contains("Day") -> ctx.resources
                .getIdentifier("ic_sun", "drawable", pkg)
            else -> 0
        }
        if (iconRes != 0) {
            views.setImageViewResource(id("w_mode_icon"), iconRes)
            views.setViewVisibility(
                id("w_mode_icon"), android.view.View.VISIBLE
            )
        } else {
            views.setViewVisibility(
                id("w_mode_icon"), android.view.View.GONE
            )
        }

        val tap = PendingIntent.getActivity(
            ctx, 0,
            Intent(ctx, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or
                PendingIntent.FLAG_UPDATE_CURRENT
        )
        views.setOnClickPendingIntent(id("widget_root"), tap)

        for (wid in ids) mgr.updateAppWidget(wid, views)
    }
}
