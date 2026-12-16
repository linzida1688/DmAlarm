package com.dmalarm.app

import android.app.Activity
import android.app.AlarmManager
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.CalendarContract
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import org.json.JSONArray
import org.json.JSONObject
import java.util.TimeZone

object AlarmConstants {
    const val PREFS_NAME = "dmalarm_store"
    const val KEY_ALARMS = "alarms_map"
    const val CHANNEL_ID = "dmalarm_ring_v1"
    const val CHANNEL_NAME = "到梦抢号强提醒闹钟"
    const val SYNC_CHANNEL_ID = "dmalarm_sync_v1"
    const val SYNC_CHANNEL_NAME = "到梦网页同步提醒"

    const val ACTION_ALARM_FIRE = "com.dmalarm.app.ACTION_ALARM_FIRE"
    const val ACTION_PRE_ALARM_FIRE = "com.dmalarm.app.ACTION_PRE_ALARM_FIRE"
    const val ACTION_STOP_RING = "com.dmalarm.app.ACTION_STOP_RING"
    const val ACTION_OPEN_SIGNUP = "com.dmalarm.app.ACTION_OPEN_SIGNUP"
    const val ACTION_WEB_KEEPALIVE = "com.dmalarm.app.ACTION_WEB_KEEPALIVE"

    const val EXTRA_ID = "alarm_id"
    const val EXTRA_REQ_CODE = "req_code"
    const val EXTRA_TITLE = "title"
    const val EXTRA_SIGNUP_TIME = "signup_time"
    const val EXTRA_QUOTA = "quota"
    const val EXTRA_SHARE_URL = "share_url"
    const val EXTRA_WARN_TEXT = "warn_text"
    const val EXTRA_TRIGGER_AT = "trigger_at"
    const val EXTRA_LOCATION = "location"
    const val EXTRA_ACTIVITY_TIME = "activity_time"
    const val EXTRA_CREDITS = "credits"
    const val EXTRA_IS_PRE_ACTIVITY = "is_pre_activity"
    const val EXTRA_DIRECT_OPEN = "direct_open"
    const val EXTRA_OPEN_WEB_LOGIN = "open_web_login"
    const val EXTRA_WEB_URL = "web_url"

    const val KEY_TARGET_CREDITS = "target_credits"
    const val KEY_BASE_CREDITS = "base_credits"
    const val KEY_DISMISSED_WEB_ALARMS = "dismissed_web_alarms"
    const val KEY_DISMISSED_WEB_IDS = "dismissed_web_ids"
    const val KEY_CALENDAR_SYNC_ENABLED = "calendar_sync_enabled"
    const val PRE_ACTIVITY_OFFSET_MS = 20 * 60_000L

    const val DAOMENG_PKG = "com.jingcai.apps.qualitydev"
}

data class CreditSummary(
    val target: Double,
    val baseCredits: Double,
    val activityCredits: Double,
    val totalEarned: Double,
    val completedCount: Int
)

data class AlarmRecord(
    val id: String,
    val reqCode: Int,
    val triggerAt: Long,
    val title: String,
    val signupTime: String,
    val quota: String,
    val shareUrl: String,
    val warnText: String,
    val fired: Boolean,
    val activityTime: String = "",
    val activityStartAt: Long = 0L,
    val activityEndAt: Long = 0L,
    val location: String = "",
    val enrolled: Boolean = false,
    val slotOrder: Int = 0,
    val hasAlarm: Boolean = true,
    val credits: Double = 0.0,
    val completed: Boolean = false,
    val checkinReminderEnabled: Boolean = false,
    val checkinReminderIgnored: Boolean = false,
    val checkinFired: Boolean = false,
    val note: String = "",
    val webUrl: String = "",
    val checkedIn: Boolean = false,
    val source: String = "",
    val activityStatus: String = "",
    val intro: String = "",
    val aiCategory: String = "",
    val aiTaskTag: String = "",
    val aiIntroHash: String = "",
    val aiDraftText: String = "",
    val imageUrls: List<String> = emptyList(),
    val imagesFetched: Boolean = false
)

data class DeviceCapabilities(
    val exactAlarm: Boolean,
    val notifications: Boolean,
    val overlay: Boolean,
    val ignoringBattery: Boolean,
    val manufacturer: String
)

object AlarmStorage {
    private fun loadMap(context: Context): JSONObject {
        val prefs = context.getSharedPreferences(AlarmConstants.PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(AlarmConstants.KEY_ALARMS, "{}") ?: "{}"
        return try {
            JSONObject(raw)
        } catch (_: Exception) {
            JSONObject()
        }
    }

    private fun saveMap(context: Context, map: JSONObject) {
        val prefs = context.getSharedPreferences(AlarmConstants.PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(AlarmConstants.KEY_ALARMS, map.toString()).apply()
    }

    @Synchronized
    fun put(context: Context, record: JSONObject) {
        val id = record.optString("id")
        if (id.isEmpty()) return
        val map = loadMap(context)
        map.put(id, record)
        saveMap(context, map)
    }

    @Synchronized
    fun remove(context: Context, id: String) {
        val map = loadMap(context)
        map.remove(id)
        saveMap(context, map)
    }

    @Synchronized
    fun getRaw(context: Context, id: String): JSONObject? {
        return loadMap(context).optJSONObject(id)
    }

    @Synchronized
    fun isDismissedWebAlarm(context: Context, id: String, triggerAt: Long): Boolean {
        val prefs = context.getSharedPreferences(AlarmConstants.PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(AlarmConstants.KEY_DISMISSED_WEB_ALARMS, "{}") ?: "{}"
        val obj = try { JSONObject(raw) } catch (_: Exception) { return false }
        val stored = obj.optLong(id, -1L)
        return stored > 0L && kotlin.math.abs(stored - triggerAt) < 60_000L
    }

    @Synchronized
    fun markDismissedWebAlarm(context: Context, id: String, triggerAt: Long) {
        if (id.isEmpty() || triggerAt <= 0L) return
        val prefs = context.getSharedPreferences(AlarmConstants.PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(AlarmConstants.KEY_DISMISSED_WEB_ALARMS, "{}") ?: "{}"
        val obj = try { JSONObject(raw) } catch (_: Exception) { JSONObject() }
        obj.put(id, triggerAt)
        prefs.edit().putString(AlarmConstants.KEY_DISMISSED_WEB_ALARMS, obj.toString()).apply()
    }

    @Synchronized
    fun clearDismissedWebAlarm(context: Context, id: String) {
        if (id.isEmpty()) return
        val prefs = context.getSharedPreferences(AlarmConstants.PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(AlarmConstants.KEY_DISMISSED_WEB_ALARMS, "{}") ?: "{}"
        val obj = try { JSONObject(raw) } catch (_: Exception) { return }
        if (obj.has(id)) {
            obj.remove(id)
            prefs.edit().putString(AlarmConstants.KEY_DISMISSED_WEB_ALARMS, obj.toString()).apply()
        }
    }

    @Synchronized
    fun isDismissedWebItem(context: Context, id: String): Boolean {
        if (id.isEmpty()) return false
        val prefs = context.getSharedPreferences(AlarmConstants.PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(AlarmConstants.KEY_DISMISSED_WEB_IDS, "{}") ?: "{}"
        val obj = try { JSONObject(raw) } catch (_: Exception) { return false }
        return obj.optLong(id, 0L) > 0L
    }

    @Synchronized
    fun markDismissedWebItem(context: Context, id: String) {
        if (id.isEmpty()) return
        val prefs = context.getSharedPreferences(AlarmConstants.PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(AlarmConstants.KEY_DISMISSED_WEB_IDS, "{}") ?: "{}"
        val obj = try { JSONObject(raw) } catch (_: Exception) { JSONObject() }
        obj.put(id, System.currentTimeMillis())
        prefs.edit().putString(AlarmConstants.KEY_DISMISSED_WEB_IDS, obj.toString()).apply()
    }

    @Synchronized
    fun clearDismissedWebItem(context: Context, id: String) {
        if (id.isEmpty()) return
        val prefs = context.getSharedPreferences(AlarmConstants.PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(AlarmConstants.KEY_DISMISSED_WEB_IDS, "{}") ?: "{}"
        val obj = try { JSONObject(raw) } catch (_: Exception) { return }
        if (obj.has(id)) {
            obj.remove(id)
            prefs.edit().putString(AlarmConstants.KEY_DISMISSED_WEB_IDS, obj.toString()).apply()
        }
    }

    @Synchronized
    fun clearAllDismissedWeb(context: Context) {
        context.getSharedPreferences(AlarmConstants.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(AlarmConstants.KEY_DISMISSED_WEB_ALARMS)
            .remove(AlarmConstants.KEY_DISMISSED_WEB_IDS)
            .apply()
    }

    @Synchronized
    fun markCheckedIn(context: Context, id: String) {
        val map = loadMap(context)
        val obj = map.optJSONObject(id) ?: return
        obj.put("checkedIn", true)
        map.put(id, obj)
        saveMap(context, map)
    }

    @Synchronized
    fun mergeSyncedActivity(
        context: Context,
        id: String,
        title: String,
        activityTime: String,
        activityStartAt: Long,
        activityEndAt: Long,
        location: String,
        signupTime: String,
        quota: String,
        credits: Double,
        warnText: String,
        webUrl: String,
        enrolled: Boolean?,
        checkedIn: Boolean?,
        source: String,
        activityStatus: String = "",
        intro: String = "",
        imageUrls: List<String> = emptyList(),
        imagesFetched: Boolean = false
    ) {
        if (id.isEmpty()) return
        val map = loadMap(context)
        val existed = map.has(id)
        val obj = map.optJSONObject(id) ?: JSONObject().apply {
            val rc = (id.hashCode() and 0x0fffffff) % 900_000 + 1000
            put("id", id)
            put("reqCode", rc)
            put("triggerAt", 0L)
            put("hasAlarm", false)
            put("fired", false)
            put("shareUrl", "")
        }
        if (title.isNotBlank()) obj.put("title", title.trim())
        if (activityStartAt > 0L) {
            obj.put("activityStartAt", activityStartAt)
            if (activityEndAt > 0L) obj.put("activityEndAt", activityEndAt)
            if (activityTime.isNotEmpty()) obj.put("activityTime", activityTime)
        } else if (activityTime.isNotEmpty() && obj.optString("activityTime").isEmpty()) {
            obj.put("activityTime", activityTime)
        }
        if (location.isNotBlank()) obj.put("location", location.trim())
        if (signupTime.isNotBlank() && obj.optString("signupTime").isEmpty()) obj.put("signupTime", signupTime)
        if (quota.isNotBlank()) obj.put("quota", quota)
        if (credits > 0.0 && (obj.optDouble("credits", 0.0) <= 0.0 || !existed)) {
            obj.put("credits", credits)
        }
        if (warnText.isNotBlank() && obj.optString("warnText").isEmpty()) obj.put("warnText", warnText)
        if (webUrl.isNotBlank()) obj.put("webUrl", webUrl)
        if (enrolled == true) obj.put("enrolled", true)
        if (checkedIn == true) obj.put("checkedIn", true)
        if (activityStatus.isNotBlank()) obj.put("activityStatus", activityStatus)
        val oldIntro = obj.optString("intro", "")
        if (intro.isNotBlank() && (
                intro.trim().length >= oldIntro.length ||
                    (intro.contains("【参与须知】") && !oldIntro.contains("【参与须知】")) ||
                    oldIntro.contains("<br", ignoreCase = true)
                )
        ) {
            obj.put("intro", intro.trim().take(3000))
        }
        if (imageUrls.isNotEmpty()) {
            putImageUrls(obj, imageUrls)
        }
        if (imagesFetched) {
            obj.put("imagesFetched", true)
        }
        if (obj.optString("source").isEmpty() && source.isNotBlank()) obj.put("source", source)
        map.put(id, obj)
        saveMap(context, map)
    }

    private fun parseImageUrls(obj: JSONObject): List<String> {
        val arr = obj.optJSONArray("imageUrls") ?: return emptyList()
        val list = ArrayList<String>(arr.length())
        for (i in 0 until arr.length()) {
            val u = arr.optString(i, "").trim()
            if (u.isNotEmpty() && !list.contains(u)) list.add(u)
        }
        return list
    }

    private fun putImageUrls(obj: JSONObject, urls: List<String>) {
        val arr = JSONArray()
        val seen = HashSet<String>()
        for (u in urls) {
            val clean = u.trim()
            if (clean.isNotEmpty() && seen.add(clean)) {
                arr.put(clean)
            }
        }
        obj.put("imageUrls", arr)
    }

    @Synchronized
    fun markFired(context: Context, id: String) {
        val map = loadMap(context)
        val obj = map.optJSONObject(id) ?: return
        obj.put("fired", true)
        map.put(id, obj)
        saveMap(context, map)
    }

    @Synchronized
    fun markCheckinFired(context: Context, id: String) {
        val map = loadMap(context)
        val obj = map.optJSONObject(id) ?: return
        obj.put("checkinFired", true)
        map.put(id, obj)
        saveMap(context, map)
    }

    @Synchronized
    fun clearAlarmFlag(context: Context, id: String) {
        val map = loadMap(context)
        val obj = map.optJSONObject(id) ?: return
        obj.put("hasAlarm", false)
        obj.put("triggerAt", 0L)
        obj.put("fired", false)
        map.put(id, obj)
        saveMap(context, map)
    }

    @Synchronized
    fun setCheckinReminderState(
        context: Context,
        id: String,
        enabled: Boolean,
        ignored: Boolean,
        fired: Boolean = false
    ) {
        val map = loadMap(context)
        val obj = map.optJSONObject(id) ?: return
        obj.put("checkinReminderEnabled", enabled)
        obj.put("checkinReminderIgnored", ignored)
        obj.put("checkinFired", fired)
        map.put(id, obj)
        saveMap(context, map)
    }

    @Synchronized
    fun getTargetCredits(context: Context): Double {
        val prefs = context.getSharedPreferences(AlarmConstants.PREFS_NAME, Context.MODE_PRIVATE)
        val v = prefs.getFloat(AlarmConstants.KEY_TARGET_CREDITS, 60f).toDouble()
        return if (v > 0.0) v else 60.0
    }

    @Synchronized
    fun isCalendarSyncEnabled(context: Context): Boolean {
        return context.getSharedPreferences(AlarmConstants.PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(AlarmConstants.KEY_CALENDAR_SYNC_ENABLED, false)
    }

    @Synchronized
    fun setCalendarSyncEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(AlarmConstants.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(AlarmConstants.KEY_CALENDAR_SYNC_ENABLED, enabled)
            .apply()
    }

    @Synchronized
    fun setTargetCredits(context: Context, target: Double) {
        val safe = if (target > 0.0) target else 60.0
        context.getSharedPreferences(AlarmConstants.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putFloat(AlarmConstants.KEY_TARGET_CREDITS, safe.toFloat())
            .apply()
    }

    @Synchronized
    fun getBaseCredits(context: Context): Double {
        val prefs = context.getSharedPreferences(AlarmConstants.PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getFloat(AlarmConstants.KEY_BASE_CREDITS, 0f).toDouble().coerceAtLeast(0.0)
    }

    @Synchronized
    fun setBaseCredits(context: Context, base: Double) {
        val safe = base.coerceAtLeast(0.0)
        context.getSharedPreferences(AlarmConstants.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putFloat(AlarmConstants.KEY_BASE_CREDITS, safe.toFloat())
            .apply()
    }

    @Synchronized
    fun addBaseCredits(context: Context, delta: Double): Double {
        val next = (getBaseCredits(context) + delta).coerceAtLeast(0.0)
        setBaseCredits(context, next)
        return next
    }

    @Synchronized
    fun getCreditSummary(context: Context): CreditSummary {
        val target = getTargetCredits(context)
        val base = getBaseCredits(context)
        var activitySum = 0.0
        var doneCount = 0
        for (rec in listRecords(context)) {
            if (rec.id == "test_alarm_once") continue
            if (rec.completed) {
                doneCount++
                if (rec.credits > 0.0) activitySum += rec.credits
            }
        }
        return CreditSummary(
            target = target,
            baseCredits = base,
            activityCredits = activitySum,
            totalEarned = base + activitySum,
            completedCount = doneCount
        )
    }

    @Synchronized
    fun toggleCompleted(context: Context, id: String, creditsOverride: Double? = null): Boolean {
        val map = loadMap(context)
        val obj = map.optJSONObject(id) ?: return false
        val next = !obj.optBoolean("completed", false)
        obj.put("completed", next)
        if (creditsOverride != null && creditsOverride >= 0.0) {
            obj.put("credits", creditsOverride)
        }
        if (next) {
            obj.put("enrolled", true)
        }
        map.put(id, obj)
        saveMap(context, map)
        return next
    }

    @Synchronized
    fun listRaw(context: Context): List<JSONObject> {
        val map = loadMap(context)
        val list = ArrayList<JSONObject>()
        val keys = map.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            map.optJSONObject(k)?.let { list.add(it) }
        }
        return list
    }

    @Synchronized
    fun toggleEnrolled(context: Context, id: String): Boolean {
        val map = loadMap(context)
        val obj = map.optJSONObject(id) ?: return false
        val next = !obj.optBoolean("enrolled", false)
        obj.put("enrolled", next)
        map.put(id, obj)
        saveMap(context, map)
        return next
    }

    @Synchronized
    fun updateDetails(
        context: Context,
        id: String,
        title: String? = null,
        activityTime: String? = null,
        activityStartAt: Long? = null,
        activityEndAt: Long? = null,
        location: String? = null,
        credits: Double? = null,
        note: String? = null,
        quota: String? = null,
        signupTime: String? = null,
        webUrl: String? = null,
        intro: String? = null,
        imageUrls: List<String>? = null,
        imagesFetched: Boolean? = null
    ) {
        val map = loadMap(context)
        val obj = map.optJSONObject(id) ?: return
        if (!title.isNullOrBlank()) obj.put("title", title.trim())
        if (activityTime != null) obj.put("activityTime", activityTime)
        if (activityStartAt != null) obj.put("activityStartAt", activityStartAt)
        if (activityEndAt != null) obj.put("activityEndAt", activityEndAt)
        if (location != null) obj.put("location", location.trim())
        if (credits != null && credits >= 0.0) obj.put("credits", credits)
        if (note != null) obj.put("note", note.trim())
        if (quota != null) obj.put("quota", quota)
        if (signupTime != null) obj.put("signupTime", signupTime)
        if (!webUrl.isNullOrBlank()) obj.put("webUrl", webUrl.trim())
        if (!intro.isNullOrBlank()) obj.put("intro", intro.trim().take(3000))
        if (imageUrls != null) putImageUrls(obj, imageUrls)
        if (imagesFetched != null) obj.put("imagesFetched", imagesFetched)
        map.put(id, obj)
        saveMap(context, map)
    }

    @Synchronized
    fun updateAiClassification(
        context: Context,
        id: String,
        aiCategory: String,
        aiTaskTag: String,
        aiIntroHash: String
    ) {
        val map = loadMap(context)
        val obj = map.optJSONObject(id) ?: return
        obj.put("aiCategory", aiCategory)
        obj.put("aiTaskTag", aiTaskTag)
        obj.put("aiIntroHash", aiIntroHash)
        map.put(id, obj)
        saveMap(context, map)
    }

    @Synchronized
    fun updateAiDraft(context: Context, id: String, aiDraftText: String) {
        val map = loadMap(context)
        val obj = map.optJSONObject(id) ?: return
        obj.put("aiDraftText", aiDraftText)
        map.put(id, obj)
        saveMap(context, map)
    }

    @Synchronized
    fun clearAllAiCache(context: Context) {
        val map = loadMap(context)
        val keys = map.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            map.optJSONObject(k)?.apply {
                remove("aiCategory")
                remove("aiTaskTag")
                remove("aiIntroHash")
                remove("aiDraftText")
            }
        }
        saveMap(context, map)
    }

    @Synchronized
    fun promoteInSlot(context: Context, targetId: String, orderedIdsInSlot: List<String>) {
        if (orderedIdsInSlot.size < 2) return
        val newList = ArrayList<String>()
        newList.add(targetId)
        for (id in orderedIdsInSlot) {
            if (id != targetId) newList.add(id)
        }
        val map = loadMap(context)
        for ((idx, id) in newList.withIndex()) {
            map.optJSONObject(id)?.put("slotOrder", idx)
        }
        saveMap(context, map)
    }

    fun listRecords(context: Context): List<AlarmRecord> {
        return listRaw(context).map { obj ->
            val trig = obj.optLong("triggerAt", 0L)
            AlarmRecord(
                id = obj.optString("id"),
                reqCode = obj.optInt("reqCode", 1001),
                triggerAt = trig,
                title = obj.optString("title"),
                signupTime = obj.optString("signupTime"),
                quota = obj.optString("quota"),
                shareUrl = obj.optString("shareUrl"),
                warnText = obj.optString("warnText"),
                fired = obj.optBoolean("fired", false),
                activityTime = obj.optString("activityTime", ""),
                activityStartAt = obj.optLong("activityStartAt", 0L),
                activityEndAt = obj.optLong("activityEndAt", 0L),
                location = obj.optString("location", ""),
                enrolled = obj.optBoolean("enrolled", false),
                slotOrder = obj.optInt("slotOrder", 0),
                hasAlarm = obj.optBoolean("hasAlarm", trig > 0L),
                credits = obj.optDouble("credits", 0.0),
                completed = obj.optBoolean("completed", false),
                checkinReminderEnabled = obj.optBoolean("checkinReminderEnabled", false),
                checkinReminderIgnored = obj.optBoolean("checkinReminderIgnored", false),
                checkinFired = obj.optBoolean("checkinFired", false),
                note = obj.optString("note", ""),
                webUrl = obj.optString("webUrl", ""),
                checkedIn = obj.optBoolean("checkedIn", false),
                source = obj.optString("source", ""),
                activityStatus = obj.optString("activityStatus", ""),
                intro = obj.optString("intro", ""),
                aiCategory = obj.optString("aiCategory", ""),
                aiTaskTag = obj.optString("aiTaskTag", ""),
                aiIntroHash = obj.optString("aiIntroHash", ""),
                aiDraftText = obj.optString("aiDraftText", ""),
                imageUrls = parseImageUrls(obj),
                imagesFetched = obj.optBoolean("imagesFetched", false)
            )
        }.sortedBy { it.triggerAt }
    }

    @Synchronized
    fun pruneEndedRecords(context: Context, nowMs: Long = System.currentTimeMillis()): Int {
        val map = loadMap(context)
        val toRemove = ArrayList<JSONObject>()
        val keys = map.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            if (k == "test_alarm_once") continue
            val obj = map.optJSONObject(k) ?: continue
            val triggerAt = obj.optLong("triggerAt", 0L)
            val hasAlarm = obj.optBoolean("hasAlarm", triggerAt > 0L)
            val fired = obj.optBoolean("fired", false)
            if (hasAlarm && !fired && triggerAt > nowMs) continue

            val actStart = obj.optLong("activityStartAt", 0L)
            val actEnd = obj.optLong("activityEndAt", 0L)
            val rawStatus = obj.optString("activityStatus", "").trim()
            val isExplicitEnded = rawStatus == "6"
            val isPastEnd = actStart > 0L &&
                ShareTextParser.effectiveEndAt(actStart, actEnd) < nowMs - 2 * 3_600_000L
            if (isExplicitEnded || isPastEnd) {
                toRemove.add(obj)
            }
        }
        if (toRemove.isEmpty()) return 0

        var foldedCredits = 0.0
        for (obj in toRemove) {
            val id = obj.optString("id")
            if (obj.optBoolean("completed", false)) {
                val c = obj.optDouble("credits", 0.0)
                if (c > 0.0) foldedCredits += c
            }
            val reqCode = obj.optInt("reqCode", (id.hashCode() and 0x0fffffff) % 900_000 + 1000)
            AlarmHelper.cancelPendingIntentsForRecord(context, reqCode)
            if (id.isNotEmpty()) map.remove(id)
        }
        if (foldedCredits > 0.0) {
            addBaseCredits(context, foldedCredits)
        }
        saveMap(context, map)
        return toRemove.size
    }

    fun findByShareUrl(context: Context, shareUrl: String): AlarmRecord? {
        if (shareUrl.isBlank()) return null
        return listRecords(context).firstOrNull {
            it.shareUrl.isNotEmpty() && it.shareUrl == shareUrl
        }
    }

    fun findDuplicate(
        context: Context,
        id: String,
        title: String,
        signupTime: String,
        triggerAt: Long,
        shareUrl: String
    ): AlarmRecord? {
        return listRecords(context).firstOrNull { rec ->
            ShareTextParser.isDuplicateMatch(
                existingId = rec.id,
                existingTitle = rec.title,
                existingSignupTime = rec.signupTime,
                existingTriggerAt = rec.triggerAt,
                existingShareUrl = rec.shareUrl,
                newId = id,
                newTitle = title,
                newSignupTime = signupTime,
                newTriggerAt = triggerAt,
                newShareUrl = shareUrl
            )
        }
    }
}

object AlarmAudioManager {
    private var mediaPlayer: MediaPlayer? = null
    private var vibrator: Vibrator? = null
    private val handler = Handler(Looper.getMainLooper())
    private var activeNotifId: Int = -1
    private val autoStopRunnable = Runnable { stop() }

    @Synchronized
    fun start(context: Context, notifId: Int) {
        stop()
        activeNotifId = notifId
        val appCtx = context.applicationContext

        try {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)

            if (uri != null) {
                val mp = MediaPlayer()
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                mp.setAudioAttributes(attrs)
                mp.setDataSource(appCtx, uri)
                mp.isLooping = true
                mp.prepare()
                mp.start()
                mediaPlayer = mp
            }
        } catch (_: Exception) {
        }

        try {
            @Suppress("DEPRECATION")
            val vib = appCtx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            if (vib != null && vib.hasVibrator()) {
                val pattern = longArrayOf(0, 600, 400)
                if (Build.VERSION.SDK_INT >= 26) {
                    vib.vibrate(VibrationEffect.createWaveform(pattern, 0))
                } else {
                    @Suppress("DEPRECATION")
                    vib.vibrate(pattern, 0)
                }
                vibrator = vib
            }
        } catch (_: Exception) {
        }

        handler.removeCallbacks(autoStopRunnable)
        handler.postDelayed(autoStopRunnable, 60_000L)
    }

    @Synchronized
    fun stop() {
        handler.removeCallbacks(autoStopRunnable)
        try {
            mediaPlayer?.let {
                if (it.isPlaying) it.stop()
                it.release()
            }
        } catch (_: Exception) {
        } finally {
            mediaPlayer = null
        }

        try {
            vibrator?.cancel()
        } catch (_: Exception) {
        } finally {
            vibrator = null
        }
    }

    fun clearNotification(context: Context, notifId: Int = -1) {
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            val targetId = if (notifId > 0) notifId else activeNotifId
            if (targetId > 0) nm?.cancel(targetId) else nm?.cancelAll()
        } catch (_: Exception) {
        }
    }
}

data class ScheduleResult(
    val ok: Boolean,
    val needExactAlarm: Boolean = false,
    val error: String = ""
)

object AlarmHelper {
    private fun reqCodeOf(id: String): Int {
        return (id.hashCode() and 0x0fffffff) % 900_000 + 1000
    }

    internal fun safeOffsetCode(base: Int, offset: Int): Int {
        return if (base <= Int.MAX_VALUE - offset) base + offset else base - offset
    }

    private fun pendingFlags(): Int {
        return PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    }

    private fun copyOptionalFields(src: JSONObject?, dst: JSONObject) {
        if (src == null) return
        if (src.optBoolean("enrolled", false)) dst.put("enrolled", true)
        if (src.has("slotOrder")) dst.put("slotOrder", src.optInt("slotOrder", 0))
        if (src.optDouble("credits", 0.0) > 0.0 && dst.optDouble("credits", 0.0) <= 0.0) {
            dst.put("credits", src.optDouble("credits", 0.0))
        }
        if (src.has("completed")) dst.put("completed", src.optBoolean("completed", false))
        if (src.has("checkinReminderEnabled")) dst.put("checkinReminderEnabled", src.optBoolean("checkinReminderEnabled", false))
        if (src.has("checkinReminderIgnored")) dst.put("checkinReminderIgnored", src.optBoolean("checkinReminderIgnored", false))
        if (src.has("checkinFired")) dst.put("checkinFired", src.optBoolean("checkinFired", false))
        if (src.optString("note", "").isNotEmpty()) dst.put("note", src.optString("note", ""))
        if (src.optString("webUrl", "").isNotEmpty() && dst.optString("webUrl", "").isEmpty()) {
            dst.put("webUrl", src.optString("webUrl", ""))
        }
        if (src.optString("shareUrl", "").isNotEmpty() && dst.optString("shareUrl", "").isEmpty()) {
            dst.put("shareUrl", src.optString("shareUrl", ""))
        }
        if (src.has("checkedIn")) dst.put("checkedIn", src.optBoolean("checkedIn", false))
        if (dst.optString("activityStatus", "").isEmpty() && src.optString("activityStatus", "").isNotEmpty()) {
            dst.put("activityStatus", src.optString("activityStatus", ""))
        }
        if (dst.optString("intro", "").isEmpty() && src.optString("intro", "").isNotEmpty()) {
            dst.put("intro", src.optString("intro", ""))
        }
        if (src.optString("aiCategory", "").isNotEmpty()) {
            dst.put("aiCategory", src.optString("aiCategory", ""))
            dst.put("aiTaskTag", src.optString("aiTaskTag", ""))
            dst.put("aiIntroHash", src.optString("aiIntroHash", ""))
        }
        if (src.optString("aiDraftText", "").isNotEmpty() && dst.optString("aiDraftText", "").isEmpty()) {
            dst.put("aiDraftText", src.optString("aiDraftText", ""))
        }
        if (dst.optString("source", "").isEmpty() && src.optString("source", "").isNotEmpty()) {
            dst.put("source", src.optString("source", ""))
        }
        val dstImgs = dst.optJSONArray("imageUrls")
        if ((dstImgs == null || dstImgs.length() == 0) && src.has("imageUrls")) {
            val srcImgs = src.optJSONArray("imageUrls")
            if (srcImgs != null && srcImgs.length() > 0) {
                dst.put("imageUrls", srcImgs)
            }
        }
        if (!dst.optBoolean("imagesFetched", false) && src.optBoolean("imagesFetched", false)) {
            dst.put("imagesFetched", true)
        }
    }

    fun scheduleAlarm(
        context: Context,
        id: String,
        triggerAt: Long,
        title: String,
        signupTime: String,
        quota: String,
        shareUrl: String,
        warnText: String,
        activityTime: String = "",
        activityStartAt: Long = 0L,
        activityEndAt: Long = 0L,
        location: String = "",
        enrolled: Boolean = false,
        credits: Double = 0.0,
        webUrl: String = "",
        source: String = "",
        activityStatus: String = "",
        intro: String = "",
        imageUrls: List<String> = emptyList(),
        imagesFetched: Boolean = false
    ): ScheduleResult {
        if (id.isEmpty() || triggerAt <= System.currentTimeMillis()) {
            return ScheduleResult(ok = false, error = "闹钟触发时间无效或已过期")
        }

        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            ?: return ScheduleResult(ok = false, error = "无法获取系统 AlarmManager 服务")

        if (Build.VERSION.SDK_INT >= 31) {
            try {
                if (!alarmManager.canScheduleExactAlarms()) {
                    return ScheduleResult(ok = false, needExactAlarm = true, error = "请先开启“闹钟与提醒”精确闹钟权限")
                }
            } catch (_: Exception) {
            }
        }

        val existing = AlarmStorage.getRaw(context, id)
        val reqCode = existing?.optInt("reqCode", reqCodeOf(id)) ?: reqCodeOf(id)
        val record = JSONObject().apply {
            put("id", id)
            put("reqCode", reqCode)
            put("triggerAt", triggerAt)
            put("title", title)
            put("signupTime", signupTime)
            put("quota", quota)
            put("shareUrl", shareUrl)
            put("warnText", warnText)
            put("fired", false)
            put("hasAlarm", true)
            put("activityTime", activityTime)
            put("activityStartAt", activityStartAt)
            put("activityEndAt", activityEndAt)
            put("location", location)
            put("enrolled", enrolled)
            put("credits", credits)
            put("webUrl", webUrl)
            put("source", source)
            if (activityStatus.isNotBlank()) put("activityStatus", activityStatus)
            if (intro.isNotBlank()) put("intro", intro.trim().take(3000))
            if (imageUrls.isNotEmpty()) put("imageUrls", JSONArray(imageUrls.distinct()))
            if (imagesFetched) put("imagesFetched", true)
        }
        copyOptionalFields(existing, record)

        return try {
            registerAlarmClock(context, alarmManager, record)
            AlarmStorage.put(context, record)
            ScheduleResult(ok = true)
        } catch (se: SecurityException) {
            ScheduleResult(ok = false, needExactAlarm = true, error = "系统拒绝设置精确闹钟: ${se.message}")
        } catch (e: Exception) {
            ScheduleResult(ok = false, error = "设置闹钟失败: ${e.message}")
        }
    }

    fun saveScheduleOnly(
        context: Context,
        id: String,
        title: String,
        signupTime: String,
        quota: String,
        shareUrl: String,
        warnText: String,
        activityTime: String,
        activityStartAt: Long,
        activityEndAt: Long,
        location: String,
        enrolled: Boolean = false,
        credits: Double = 0.0,
        webUrl: String = "",
        source: String = "",
        activityStatus: String = "",
        intro: String = "",
        imageUrls: List<String> = emptyList(),
        imagesFetched: Boolean = false
    ) {
        val existing = AlarmStorage.getRaw(context, id)
        val reqCode = existing?.optInt("reqCode", reqCodeOf(id)) ?: reqCodeOf(id)
        val record = JSONObject().apply {
            put("id", id)
            put("reqCode", reqCode)
            put("triggerAt", 0L)
            put("title", title)
            put("signupTime", signupTime)
            put("quota", quota)
            put("shareUrl", shareUrl)
            put("warnText", warnText)
            put("fired", false)
            put("hasAlarm", false)
            put("activityTime", activityTime)
            put("activityStartAt", activityStartAt)
            put("activityEndAt", activityEndAt)
            put("location", location)
            put("enrolled", enrolled)
            put("credits", credits)
            put("webUrl", webUrl)
            put("source", source)
            if (activityStatus.isNotBlank()) put("activityStatus", activityStatus)
            if (intro.isNotBlank()) put("intro", intro.trim().take(3000))
            if (imageUrls.isNotEmpty()) put("imageUrls", JSONArray(imageUrls.distinct()))
            if (imagesFetched) put("imagesFetched", true)
        }
        copyOptionalFields(existing, record)
        AlarmStorage.put(context, record)
    }

    internal fun registerAlarmClock(context: Context, alarmManager: AlarmManager, record: JSONObject) {
        val id = record.optString("id")
        val reqCode = record.optInt("reqCode", reqCodeOf(id))
        val triggerAt = record.optLong("triggerAt", 0L)
        val title = record.optString("title")
        val signupTime = record.optString("signupTime")
        val quota = record.optString("quota")
        val shareUrl = record.optString("shareUrl")
        val warnText = record.optString("warnText")
        val location = record.optString("location")
        val activityTime = record.optString("activityTime")
        val credits = record.optDouble("credits", 0.0)
        val webUrl = record.optString("webUrl")

        val fireIntent = Intent(context, AlarmReceiver::class.java).apply {
            action = AlarmConstants.ACTION_ALARM_FIRE
            putExtra(AlarmConstants.EXTRA_ID, id)
            putExtra(AlarmConstants.EXTRA_REQ_CODE, reqCode)
            putExtra(AlarmConstants.EXTRA_TITLE, title)
            putExtra(AlarmConstants.EXTRA_SIGNUP_TIME, signupTime)
            putExtra(AlarmConstants.EXTRA_QUOTA, quota)
            putExtra(AlarmConstants.EXTRA_SHARE_URL, shareUrl)
            putExtra(AlarmConstants.EXTRA_WEB_URL, webUrl)
            putExtra(AlarmConstants.EXTRA_WARN_TEXT, warnText)
            putExtra(AlarmConstants.EXTRA_LOCATION, location)
            putExtra(AlarmConstants.EXTRA_ACTIVITY_TIME, activityTime)
            putExtra(AlarmConstants.EXTRA_CREDITS, credits)
            putExtra(AlarmConstants.EXTRA_TRIGGER_AT, triggerAt)
            putExtra(AlarmConstants.EXTRA_IS_PRE_ACTIVITY, false)
        }
        val firePending = PendingIntent.getBroadcast(context, reqCode, fireIntent, pendingFlags())

        val showIntent = Intent(context, AlarmAlertActivity::class.java).apply {
            putExtra(AlarmConstants.EXTRA_ID, id)
            putExtra(AlarmConstants.EXTRA_REQ_CODE, reqCode)
            putExtra(AlarmConstants.EXTRA_TITLE, title)
            putExtra(AlarmConstants.EXTRA_SIGNUP_TIME, signupTime)
            putExtra(AlarmConstants.EXTRA_QUOTA, quota)
            putExtra(AlarmConstants.EXTRA_SHARE_URL, shareUrl)
            putExtra(AlarmConstants.EXTRA_WEB_URL, webUrl)
            putExtra(AlarmConstants.EXTRA_WARN_TEXT, warnText)
            putExtra(AlarmConstants.EXTRA_LOCATION, location)
            putExtra(AlarmConstants.EXTRA_ACTIVITY_TIME, activityTime)
            putExtra(AlarmConstants.EXTRA_CREDITS, credits)
            putExtra(AlarmConstants.EXTRA_IS_PRE_ACTIVITY, false)
        }
        val showPending = PendingIntent.getActivity(context, reqCode, showIntent, pendingFlags())

        alarmManager.setAlarmClock(AlarmManager.AlarmClockInfo(triggerAt, showPending), firePending)
    }

    internal fun registerPreActivityClock(context: Context, alarmManager: AlarmManager, record: JSONObject) {
        val id = record.optString("id")
        val baseReqCode = record.optInt("reqCode", reqCodeOf(id))
        val preReqCode = safeOffsetCode(baseReqCode, 30000)
        val actStartAt = record.optLong("activityStartAt", 0L)
        val preTriggerAt = actStartAt - AlarmConstants.PRE_ACTIVITY_OFFSET_MS
        if (actStartAt <= 0L) return

        val title = record.optString("title")
        val signupTime = record.optString("signupTime")
        val quota = record.optString("quota")
        val shareUrl = record.optString("shareUrl")
        val warnText = record.optString("warnText")
        val location = record.optString("location")
        val actTime = record.optString("activityTime").ifEmpty { ShareTextParser.formatSlotHeader(actStartAt, record.optLong("activityEndAt", 0L)) }
        val credits = record.optDouble("credits", 0.0)
        val webUrl = record.optString("webUrl")

        val fireIntent = Intent(context, AlarmReceiver::class.java).apply {
            action = AlarmConstants.ACTION_PRE_ALARM_FIRE
            putExtra(AlarmConstants.EXTRA_ID, id)
            putExtra(AlarmConstants.EXTRA_REQ_CODE, baseReqCode)
            putExtra(AlarmConstants.EXTRA_TITLE, title)
            putExtra(AlarmConstants.EXTRA_SIGNUP_TIME, signupTime)
            putExtra(AlarmConstants.EXTRA_QUOTA, quota)
            putExtra(AlarmConstants.EXTRA_SHARE_URL, shareUrl)
            putExtra(AlarmConstants.EXTRA_WEB_URL, webUrl)
            putExtra(AlarmConstants.EXTRA_WARN_TEXT, warnText)
            putExtra(AlarmConstants.EXTRA_LOCATION, location)
            putExtra(AlarmConstants.EXTRA_ACTIVITY_TIME, actTime)
            putExtra(AlarmConstants.EXTRA_CREDITS, credits)
            putExtra(AlarmConstants.EXTRA_TRIGGER_AT, preTriggerAt)
            putExtra(AlarmConstants.EXTRA_IS_PRE_ACTIVITY, true)
        }
        val firePending = PendingIntent.getBroadcast(context, preReqCode, fireIntent, pendingFlags())

        val showIntent = Intent(context, AlarmAlertActivity::class.java).apply {
            action = AlarmConstants.ACTION_PRE_ALARM_FIRE
            putExtra(AlarmConstants.EXTRA_ID, id)
            putExtra(AlarmConstants.EXTRA_REQ_CODE, preReqCode)
            putExtra(AlarmConstants.EXTRA_TITLE, title)
            putExtra(AlarmConstants.EXTRA_SIGNUP_TIME, signupTime)
            putExtra(AlarmConstants.EXTRA_QUOTA, quota)
            putExtra(AlarmConstants.EXTRA_SHARE_URL, shareUrl)
            putExtra(AlarmConstants.EXTRA_WEB_URL, webUrl)
            putExtra(AlarmConstants.EXTRA_WARN_TEXT, warnText)
            putExtra(AlarmConstants.EXTRA_LOCATION, location)
            putExtra(AlarmConstants.EXTRA_ACTIVITY_TIME, actTime)
            putExtra(AlarmConstants.EXTRA_CREDITS, credits)
            putExtra(AlarmConstants.EXTRA_IS_PRE_ACTIVITY, true)
        }
        val showPending = PendingIntent.getActivity(context, preReqCode, showIntent, pendingFlags())

        alarmManager.setAlarmClock(AlarmManager.AlarmClockInfo(preTriggerAt, showPending), firePending)
    }

    fun schedulePreActivityReminder(context: Context, id: String): ScheduleResult {
        val record = AlarmStorage.getRaw(context, id)
            ?: return ScheduleResult(ok = false, error = "未找到该活动记录")
        val actStart = record.optLong("activityStartAt", 0L)
        if (actStart <= 0L) {
            return ScheduleResult(ok = false, error = "请先为该活动设置开始时间")
        }
        val preTriggerAt = actStart - AlarmConstants.PRE_ACTIVITY_OFFSET_MS
        if (preTriggerAt <= System.currentTimeMillis()) {
            return ScheduleResult(ok = false, error = "距离活动开始已不足 20 分钟")
        }
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            ?: return ScheduleResult(ok = false, error = "无法获取系统 AlarmManager 服务")
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                if (!alarmManager.canScheduleExactAlarms()) {
                    return ScheduleResult(ok = false, needExactAlarm = true, error = "请先开启“闹钟与提醒”精确闹钟权限")
                }
            } catch (_: Exception) {
            }
        }
        return try {
            registerPreActivityClock(context, alarmManager, record)
            AlarmStorage.setCheckinReminderState(context, id, enabled = true, ignored = false, fired = false)
            ScheduleResult(ok = true)
        } catch (se: SecurityException) {
            ScheduleResult(ok = false, needExactAlarm = true, error = "系统拒绝设置精确闹钟: ${se.message}")
        } catch (e: Exception) {
            ScheduleResult(ok = false, error = "设置活动前提醒失败: ${e.message}")
        }
    }

    fun cancelPreActivityReminder(context: Context, id: String, markIgnored: Boolean) {
        try {
            val raw = AlarmStorage.getRaw(context, id)
            val baseReqCode = raw?.optInt("reqCode", reqCodeOf(id)) ?: reqCodeOf(id)
            val preReqCode = safeOffsetCode(baseReqCode, 30000)
            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            val preFireIntent = Intent(context, AlarmReceiver::class.java).apply {
                action = AlarmConstants.ACTION_PRE_ALARM_FIRE
            }
            val prePending = PendingIntent.getBroadcast(context, preReqCode, preFireIntent, pendingFlags())
            alarmManager?.cancel(prePending)
            prePending.cancel()
        } catch (_: Exception) {
        }
        AlarmStorage.setCheckinReminderState(context, id, enabled = false, ignored = markIgnored, fired = false)
    }

    fun cancelSignupAlarmOnly(context: Context, id: String): Boolean {
        return try {
            val raw = AlarmStorage.getRaw(context, id)
            if (raw != null && raw.optString("source") == "web_focuse") {
                val trig = raw.optLong("triggerAt", 0L)
                if (trig > System.currentTimeMillis()) {
                    AlarmStorage.markDismissedWebAlarm(context, id, trig)
                }
            }
            val reqCode = raw?.optInt("reqCode", reqCodeOf(id)) ?: reqCodeOf(id)
            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            val fireIntent = Intent(context, AlarmReceiver::class.java).apply {
                action = AlarmConstants.ACTION_ALARM_FIRE
            }
            val firePending = PendingIntent.getBroadcast(context, reqCode, fireIntent, pendingFlags())
            alarmManager?.cancel(firePending)
            firePending.cancel()
            AlarmStorage.clearAlarmFlag(context, id)
            if (raw != null) {
                val calTitle = "【抢到梦】${raw.optString("title")}"
                removeCalendarReminder(context, calTitle, raw.optLong("triggerAt", 0L))
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun cancelUnfavoritedWebAlarm(context: Context, id: String): Boolean {
        return try {
            val raw = AlarmStorage.getRaw(context, id)
            val reqCode = raw?.optInt("reqCode", reqCodeOf(id)) ?: reqCodeOf(id)
            cancelPendingIntentsForRecord(context, reqCode)

            if (raw != null) {
                val calTitle = "【抢到梦】${raw.optString("title")}"
                removeCalendarReminder(context, calTitle, raw.optLong("triggerAt", 0L))
            }
            AlarmStorage.remove(context, id)
            true
        } catch (_: Exception) {
            false
        }
    }

    internal fun cancelPendingIntentsForRecord(context: Context, reqCode: Int) {
        try {
            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            val fireIntent = Intent(context, AlarmReceiver::class.java).apply {
                action = AlarmConstants.ACTION_ALARM_FIRE
            }
            val firePending = PendingIntent.getBroadcast(context, reqCode, fireIntent, pendingFlags())
            alarmManager?.cancel(firePending)
            firePending.cancel()

            val preReqCode = safeOffsetCode(reqCode, 30000)
            val preIntent = Intent(context, AlarmReceiver::class.java).apply {
                action = AlarmConstants.ACTION_PRE_ALARM_FIRE
            }
            val prePending = PendingIntent.getBroadcast(context, preReqCode, preIntent, pendingFlags())
            alarmManager?.cancel(prePending)
            prePending.cancel()
        } catch (_: Exception) {
        }
    }

    fun cancelAlarm(context: Context, id: String): Double {
        var preservedCredits = 0.0
        try {
            val raw = AlarmStorage.getRaw(context, id)
            if (raw != null && id != "test_alarm_once") {
                val src = raw.optString("source")
                if (id.startsWith("act_") || src.startsWith("web")) {
                    AlarmStorage.markDismissedWebItem(context, id)
                }
                if (src == "web_focuse") {
                    val trig = raw.optLong("triggerAt", 0L)
                    if (trig > System.currentTimeMillis()) {
                        AlarmStorage.markDismissedWebAlarm(context, id, trig)
                    }
                }
                val completed = raw.optBoolean("completed", false)
                val credits = raw.optDouble("credits", 0.0)
                if (completed && credits > 0.0) {
                    AlarmStorage.addBaseCredits(context, credits)
                    preservedCredits = credits
                }
            }
            val reqCode = raw?.optInt("reqCode", reqCodeOf(id)) ?: reqCodeOf(id)
            cancelPendingIntentsForRecord(context, reqCode)

            if (raw != null) {
                val calTitle = "【抢到梦】${raw.optString("title")}"
                removeCalendarReminder(context, calTitle, raw.optLong("triggerAt", 0L))
            }
            AlarmStorage.remove(context, id)
        } catch (_: Exception) {
        }
        return preservedCredits
    }

    fun stopRinging(context: Context) {
        AlarmAudioManager.stop()
        AlarmAudioManager.clearNotification(context)
    }

    fun extractNumericActivityId(id: String = "", shareUrl: String = "", webUrl: String = ""): String {
        Regex("""^act_(\d+)$""").find(id.trim())?.groupValues?.getOrNull(1)?.let { return it }
        Regex("""[?&]activityid=(\d+)""", RegexOption.IGNORE_CASE).find(webUrl)?.groupValues?.getOrNull(1)?.let { return it }
        Regex("""[?&]id=(\d+)""").find(shareUrl)?.groupValues?.getOrNull(1)?.let { return it }
        return ""
    }

    fun buildDaomengSchemeUrl(activityId: String): String {
        return "dmkj://?id=$activityId&type=v2_4"
    }

    fun openShareUrl(context: Context, url: String, id: String = "", webUrl: String = ""): Boolean {
        val numericId = extractNumericActivityId(id, url, webUrl)
        if (numericId.isNotEmpty()) {
            val schemeUri = Uri.parse(buildDaomengSchemeUrl(numericId))
            val pkgIntent = Intent(Intent.ACTION_VIEW, schemeUri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                setPackage(AlarmConstants.DAOMENG_PKG)
            }
            if (tryStart(context, pkgIntent)) return true

            val genericIntent = Intent(Intent.ACTION_VIEW, schemeUri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (tryStart(context, genericIntent)) return true
        }

        if (url.isNotBlank()) {
            val webIntent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (tryStart(context, webIntent)) return true
        }
        if (openDaomengApp(context)) return true
        if (webUrl.isNotBlank()) {
            return tryStart(context, Intent(Intent.ACTION_VIEW, Uri.parse(webUrl)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        }
        return false
    }

    fun openDaomengApp(context: Context): Boolean {
        return try {
            val launch = context.packageManager.getLaunchIntentForPackage(AlarmConstants.DAOMENG_PKG)
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launch)
                true
            } else {
                false
            }
        } catch (_: Exception) {
            false
        }
    }

    fun getCapabilities(context: Context): DeviceCapabilities {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager

        val exactOk = if (Build.VERSION.SDK_INT >= 31) {
            try { am?.canScheduleExactAlarms() ?: false } catch (_: Exception) { false }
        } else true

        val notifOk = try { nm?.areNotificationsEnabled() ?: true } catch (_: Exception) { true }
        val overlayOk = try { Settings.canDrawOverlays(context) } catch (_: Exception) { false }
        val batteryOk = try { pm?.isIgnoringBatteryOptimizations(context.packageName) ?: false } catch (_: Exception) { false }

        return DeviceCapabilities(
            exactAlarm = exactOk,
            notifications = notifOk,
            overlay = overlayOk,
            ignoringBattery = batteryOk,
            manufacturer = Build.MANUFACTURER ?: ""
        )
    }

    fun requestNotificationPermission(activity: Activity) {
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                activity.requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 9527)
            } catch (_: Exception) {
            }
        }
    }

    fun openExactAlarmSettings(context: Context) {
        if (Build.VERSION.SDK_INT >= 31) {
            val intent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                data = Uri.parse("package:${context.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (tryStart(context, intent)) return
        }
        openAppDetailsSettings(context)
    }

    fun openOverlaySettings(context: Context) {
        val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION).apply {
            data = Uri.parse("package:${context.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStart(context, intent)) return
        openAppDetailsSettings(context)
    }

    fun openNotificationSettings(context: Context) {
        if (Build.VERSION.SDK_INT >= 26) {
            val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (tryStart(context, intent)) return
        }
        openAppDetailsSettings(context)
    }

    fun openMiuiAutostart(context: Context) {
        val candidates = listOf(
            Intent().apply {
                setClassName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")
                putExtra("extra_pkgname", context.packageName)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            Intent("miui.intent.action.APP_PERM_EDITOR").apply {
                setClassName("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity")
                putExtra("extra_pkgname", context.packageName)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        )
        for (it in candidates) {
            if (tryStart(context, it)) return
        }
        openAppDetailsSettings(context)
    }

    fun openBatterySettings(context: Context) {
        val appName = try {
            context.applicationInfo.loadLabel(context.packageManager).toString()
        } catch (_: Exception) {
            "到梦抢号闹钟"
        }
        val miuiBattery = Intent().apply {
            setClassName("com.miui.powerkeeper", "com.miui.powerkeeper.ui.HiddenAppsConfigActivity")
            putExtra("package_name", context.packageName)
            putExtra("package_label", appName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStart(context, miuiBattery)) return

        val sysBattery = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStart(context, sysBattery)) return
        openAppDetailsSettings(context)
    }

    fun openAppDetailsSettings(context: Context) {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.parse("package:${context.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        tryStart(context, intent)
    }

    fun addCalendarReminder(
        context: Context,
        title: String,
        desc: String,
        triggerAt: Long,
        allowIntentFallback: Boolean = true
    ): Boolean {
        if (triggerAt <= 0L) return false
        val hasWrite = context.checkSelfPermission("android.permission.WRITE_CALENDAR") == PackageManager.PERMISSION_GRANTED &&
            context.checkSelfPermission("android.permission.READ_CALENDAR") == PackageManager.PERMISSION_GRANTED

        if (hasWrite) {
            try {
                val resolver = context.contentResolver
                var calendarId = 1L
                resolver.query(
                    CalendarContract.Calendars.CONTENT_URI,
                    arrayOf(CalendarContract.Calendars._ID),
                    null,
                    null,
                    null
                )?.use {
                    if (it.moveToFirst()) calendarId = it.getLong(0)
                }

                val values = ContentValues().apply {
                    put(CalendarContract.Events.CALENDAR_ID, calendarId)
                    put(CalendarContract.Events.TITLE, title)
                    put(CalendarContract.Events.DESCRIPTION, desc)
                    put(CalendarContract.Events.DTSTART, triggerAt)
                    put(CalendarContract.Events.DTEND, triggerAt + 15 * 60 * 1000L)
                    put(CalendarContract.Events.HAS_ALARM, 1)
                    put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().id)
                }
                val eventId = resolver.insert(CalendarContract.Events.CONTENT_URI, values)
                    ?.lastPathSegment?.toLongOrNull()
                if (eventId != null) {
                    val rem = ContentValues().apply {
                        put(CalendarContract.Reminders.EVENT_ID, eventId)
                        put(CalendarContract.Reminders.MINUTES, 0)
                        put(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT)
                    }
                    resolver.insert(CalendarContract.Reminders.CONTENT_URI, rem)
                    return true
                }
            } catch (_: Exception) {
            }
        }

        if (!allowIntentFallback) return false

        return try {
            val intent = Intent(Intent.ACTION_INSERT).apply {
                data = CalendarContract.Events.CONTENT_URI
                putExtra(CalendarContract.Events.TITLE, title)
                putExtra(CalendarContract.Events.DESCRIPTION, desc)
                putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, triggerAt)
                putExtra(CalendarContract.EXTRA_EVENT_END_TIME, triggerAt + 15 * 60 * 1000L)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun removeCalendarReminder(context: Context, title: String, triggerAt: Long) {
        if (triggerAt <= 0L || title.isBlank()) return
        val hasPerm = context.checkSelfPermission("android.permission.WRITE_CALENDAR") == PackageManager.PERMISSION_GRANTED &&
            context.checkSelfPermission("android.permission.READ_CALENDAR") == PackageManager.PERMISSION_GRANTED
        if (!hasPerm) return
        try {
            val where = "${CalendarContract.Events.TITLE}=? AND ${CalendarContract.Events.DTSTART} BETWEEN ? AND ?"
            val args = arrayOf(title, (triggerAt - 60_000L).toString(), (triggerAt + 60_000L).toString())
            context.contentResolver.delete(CalendarContract.Events.CONTENT_URI, where, args)
        } catch (_: Exception) {
        }
    }

    fun restorePendingAlarms(context: Context): Int {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return 0
        val now = System.currentTimeMillis()
        var restored = 0
        for (record in AlarmStorage.listRaw(context)) {
            val triggerAt = record.optLong("triggerAt", 0L)
            val hasAlarm = record.optBoolean("hasAlarm", triggerAt > 0L)
            val fired = record.optBoolean("fired", false)
            if (hasAlarm && !fired && triggerAt > now - 30_000L) {
                try {
                    registerAlarmClock(context, am, record)
                    restored++
                } catch (_: Exception) {
                }
            }
            val actStart = record.optLong("activityStartAt", 0L)
            val preEnabled = record.optBoolean("checkinReminderEnabled", false)
            val preIgnored = record.optBoolean("checkinReminderIgnored", false)
            val preFired = record.optBoolean("checkinFired", false)
            val preTriggerAt = actStart - AlarmConstants.PRE_ACTIVITY_OFFSET_MS
            if (preEnabled && !preIgnored && !preFired && actStart > 0L && preTriggerAt > now - 30_000L) {
                try {
                    registerPreActivityClock(context, am, record)
                    restored++
                } catch (_: Exception) {
                }
            }
        }
        return restored
    }

    private fun tryStart(context: Context, intent: Intent): Boolean {
        return try {
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Opens QQ group card directly via mqqapi scheme, falling back to launching QQ/TIM.
     * Returns: 1 = opened group card directly, 2 = launched QQ/TIM home, 0 = QQ not installed.
     */
    fun openQqGroup(context: Context, groupNumber: String): Int {
        val cleanNum = groupNumber.filter { it.isDigit() }
        if (cleanNum.isEmpty()) return 0
        try {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
            cm?.setPrimaryClip(android.content.ClipData.newPlainText("QQ群号", cleanNum))
        } catch (_: Exception) {
        }
        val mqqUri = Uri.parse(
            "mqqapi://card/show_pslcard?src_type=internal&version=1&uin=$cleanNum&card_type=group&source=qrcode"
        )
        for (pkg in listOf("com.tencent.mobileqq", "com.tencent.tim", null)) {
            val intent = Intent(Intent.ACTION_VIEW, mqqUri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (pkg != null) setPackage(pkg)
            }
            if (tryStart(context, intent)) return 1
        }
        val pm = context.packageManager
        for (pkg in listOf("com.tencent.mobileqq", "com.tencent.tim")) {
            val launch = pm.getLaunchIntentForPackage(pkg)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (launch != null && tryStart(context, launch)) return 2
        }
        return 0
    }

    fun decodeQrFromBitmap(bitmap: Bitmap): String {
        val candidates = ArrayList<Bitmap>(2)
        val created = ArrayList<Bitmap>()
        try {
            val maxDim = maxOf(bitmap.width, bitmap.height)
            if (maxDim > 1600) {
                val scale = 1600f / maxDim.toFloat()
                val scaled = Bitmap.createScaledBitmap(
                    bitmap,
                    (bitmap.width * scale).toInt().coerceAtLeast(1),
                    (bitmap.height * scale).toInt().coerceAtLeast(1),
                    true
                )
                candidates.add(scaled)
                created.add(scaled)
            } else {
                candidates.add(bitmap)
            }
            if (maxDim > 900) {
                val scale2 = 800f / maxDim.toFloat()
                val scaled2 = Bitmap.createScaledBitmap(
                    bitmap,
                    (bitmap.width * scale2).toInt().coerceAtLeast(1),
                    (bitmap.height * scale2).toInt().coerceAtLeast(1),
                    true
                )
                candidates.add(scaled2)
                created.add(scaled2)
            }
            val hints = mapOf(
                DecodeHintType.TRY_HARDER to true,
                DecodeHintType.CHARACTER_SET to "UTF-8"
            )
            val reader = MultiFormatReader()
            for (cand in candidates) {
                val w = cand.width
                val h = cand.height
                if (w <= 0 || h <= 0) continue
                val pixels = IntArray(w * h)
                cand.getPixels(pixels, 0, w, 0, 0, w, h)
                val source = RGBLuminanceSource(w, h, pixels)
                try {
                    reader.reset()
                    val text = reader.decode(BinaryBitmap(HybridBinarizer(source)), hints).text.orEmpty().trim()
                    if (text.isNotEmpty()) return text
                } catch (_: Exception) {
                }
                try {
                    reader.reset()
                    val invText = reader.decode(BinaryBitmap(HybridBinarizer(source.invert())), hints).text.orEmpty().trim()
                    if (invText.isNotEmpty()) return invText
                } catch (_: Exception) {
                }
            }
        } catch (_: Exception) {
        } finally {
            for (b in created) {
                if (b !== bitmap && !b.isRecycled) b.recycle()
            }
        }
        return ""
    }
}

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action == AlarmConstants.ACTION_WEB_KEEPALIVE) {
            if (WebSyncStorage.getToken(context).isEmpty() ||
                !WebSyncStorage.isAutoSyncEnabled(context) ||
                WebSyncStorage.isExpired(context)
            ) {
                WebSyncScheduler.cancelKeepAliveAlarm(context)
                return
            }
            val pending = goAsync()
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            @Suppress("DEPRECATION")
            val wl = try {
                pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "dmalarm:WebKeepAlive")?.apply {
                    acquire(25_000L)
                }
            } catch (_: Exception) {
                null
            }
            WebSyncEngine.runKeepAliveOrSyncAsync(context.applicationContext) {
                try {
                    if (WebSyncStorage.getToken(context.applicationContext).isNotEmpty() &&
                        WebSyncStorage.isAutoSyncEnabled(context.applicationContext) &&
                        !WebSyncStorage.isExpired(context.applicationContext)
                    ) {
                        WebSyncScheduler.scheduleNextKeepAliveAlarm(context.applicationContext)
                    }
                } finally {
                    try {
                        if (wl?.isHeld == true) wl.release()
                    } catch (_: Exception) {
                    }
                    try {
                        pending.finish()
                    } catch (_: Exception) {
                    }
                }
            }
            return
        }

        val reqCode = intent.getIntExtra(AlarmConstants.EXTRA_REQ_CODE, 1001)

        if (action == AlarmConstants.ACTION_STOP_RING) {
            AlarmAudioManager.stop()
            AlarmAudioManager.clearNotification(context, reqCode)
            return
        }

        if (action == AlarmConstants.ACTION_OPEN_SIGNUP) {
            AlarmAudioManager.stop()
            AlarmAudioManager.clearNotification(context, reqCode)
            val shareUrl = intent.getStringExtra(AlarmConstants.EXTRA_SHARE_URL) ?: ""
            val id = intent.getStringExtra(AlarmConstants.EXTRA_ID) ?: ""
            val webUrl = intent.getStringExtra(AlarmConstants.EXTRA_WEB_URL) ?: ""
            AlarmHelper.openShareUrl(context, shareUrl, id, webUrl)
            return
        }

        val isPreActivity = action == AlarmConstants.ACTION_PRE_ALARM_FIRE ||
            intent.getBooleanExtra(AlarmConstants.EXTRA_IS_PRE_ACTIVITY, false)
        if (action != AlarmConstants.ACTION_ALARM_FIRE && !isPreActivity) return

        val id = intent.getStringExtra(AlarmConstants.EXTRA_ID) ?: ""
        val title = intent.getStringExtra(AlarmConstants.EXTRA_TITLE) ?: "到梦空间活动"
        val signupTime = intent.getStringExtra(AlarmConstants.EXTRA_SIGNUP_TIME) ?: ""
        val quota = intent.getStringExtra(AlarmConstants.EXTRA_QUOTA) ?: ""
        val shareUrl = intent.getStringExtra(AlarmConstants.EXTRA_SHARE_URL) ?: ""
        val webUrl = intent.getStringExtra(AlarmConstants.EXTRA_WEB_URL) ?: ""
        val warnText = intent.getStringExtra(AlarmConstants.EXTRA_WARN_TEXT) ?: ""
        val location = intent.getStringExtra(AlarmConstants.EXTRA_LOCATION) ?: ""
        val activityTime = intent.getStringExtra(AlarmConstants.EXTRA_ACTIVITY_TIME) ?: ""
        val credits = intent.getDoubleExtra(AlarmConstants.EXTRA_CREDITS, 0.0)

        val notifId = if (isPreActivity) AlarmHelper.safeOffsetCode(reqCode, 30000) else reqCode

        if (id.isNotEmpty()) {
            if (isPreActivity) AlarmStorage.markCheckinFired(context, id)
            else AlarmStorage.markFired(context, id)
        }

        try {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            @Suppress("DEPRECATION")
            val wl = pm?.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "dmalarm:RingWakeLock"
            )
            wl?.acquire(15_000L)
        } catch (_: Exception) {
        }

        AlarmAudioManager.start(context, notifId)

        val alertIntent = Intent(context, AlarmAlertActivity::class.java).apply {
            this.action = if (isPreActivity) AlarmConstants.ACTION_PRE_ALARM_FIRE else AlarmConstants.ACTION_ALARM_FIRE
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
            putExtra(AlarmConstants.EXTRA_ID, id)
            putExtra(AlarmConstants.EXTRA_REQ_CODE, notifId)
            putExtra(AlarmConstants.EXTRA_TITLE, title)
            putExtra(AlarmConstants.EXTRA_SIGNUP_TIME, signupTime)
            putExtra(AlarmConstants.EXTRA_QUOTA, quota)
            putExtra(AlarmConstants.EXTRA_SHARE_URL, shareUrl)
            putExtra(AlarmConstants.EXTRA_WEB_URL, webUrl)
            putExtra(AlarmConstants.EXTRA_WARN_TEXT, warnText)
            putExtra(AlarmConstants.EXTRA_LOCATION, location)
            putExtra(AlarmConstants.EXTRA_ACTIVITY_TIME, activityTime)
            putExtra(AlarmConstants.EXTRA_CREDITS, credits)
            putExtra(AlarmConstants.EXTRA_IS_PRE_ACTIVITY, isPreActivity)
        }

        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val fullScreenPending = PendingIntent.getActivity(context, notifId, alertIntent, flags)

        val stopReqCode = AlarmHelper.safeOffsetCode(reqCode, if (isPreActivity) 40000 else 10000)
        val stopIntent = Intent(context, AlarmReceiver::class.java).apply {
            this.action = AlarmConstants.ACTION_STOP_RING
            putExtra(AlarmConstants.EXTRA_REQ_CODE, notifId)
        }
        val stopPending = PendingIntent.getBroadcast(context, stopReqCode, stopIntent, flags)

        val openReqCode = AlarmHelper.safeOffsetCode(reqCode, if (isPreActivity) 50000 else 20000)
        val openActivityIntent = Intent(context, AlarmAlertActivity::class.java).apply {
            this.action = AlarmConstants.ACTION_OPEN_SIGNUP
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
            putExtra(AlarmConstants.EXTRA_REQ_CODE, notifId)
            putExtra(AlarmConstants.EXTRA_ID, id)
            putExtra(AlarmConstants.EXTRA_SHARE_URL, shareUrl)
            putExtra(AlarmConstants.EXTRA_WEB_URL, webUrl)
            putExtra(AlarmConstants.EXTRA_DIRECT_OPEN, true)
        }
        val openPending = PendingIntent.getActivity(context, openReqCode, openActivityIntent, flags)

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        if (nm != null) {
            if (Build.VERSION.SDK_INT >= 26) {
                val ch = NotificationChannel(
                    AlarmConstants.CHANNEL_ID,
                    AlarmConstants.CHANNEL_NAME,
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "到梦空间开抢时间与签到前强提醒闹钟"
                    enableVibration(true)
                    setBypassDnd(true)
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                    setSound(null, null)
                }
                nm.createNotificationChannel(ch)
            }

            val contentText = if (isPreActivity) {
                buildString {
                    if (location.isNotEmpty()) append("📍 $location")
                    if (activityTime.isNotEmpty()) {
                        if (isNotEmpty()) append(" · ")
                        append(activityTime)
                    }
                    if (isEmpty()) append("距离活动开始还有 20 分钟，请准备签到")
                }
            } else {
                buildString {
                    if (signupTime.isNotEmpty()) append("报名：$signupTime")
                    if (quota.isNotEmpty()) {
                        if (isNotEmpty()) append(" · ")
                        append("名额：$quota")
                    }
                    if (isEmpty()) append("请立即打开到梦空间准备抢报")
                }
            }

            @Suppress("DEPRECATION")
            val builder = if (Build.VERSION.SDK_INT >= 26) {
                Notification.Builder(context, AlarmConstants.CHANNEL_ID)
            } else {
                Notification.Builder(context)
            }

            @Suppress("DEPRECATION")
            val openAction = Notification.Action.Builder(
                android.R.drawable.ic_media_play,
                if (isPreActivity) "查看活动" else "去报名",
                openPending
            ).build()

            @Suppress("DEPRECATION")
            val stopAction = Notification.Action.Builder(
                android.R.drawable.ic_menu_close_clear_cancel,
                "关闭闹铃",
                stopPending
            ).build()

            builder
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle(if (isPreActivity) "20分钟后开始：$title" else "即将开抢：$title")
                .setContentText(contentText)
                .setContentIntent(fullScreenPending)
                .setDeleteIntent(stopPending)
                .setCategory(Notification.CATEGORY_ALARM)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .addAction(openAction)
                .addAction(stopAction)
                .setFullScreenIntent(fullScreenPending, true)
                .setAutoCancel(true)
                .setOngoing(true)

            if (Build.VERSION.SDK_INT < 26) {
                @Suppress("DEPRECATION")
                builder.setPriority(Notification.PRIORITY_MAX)
            }

            nm.notify(notifId, builder.build())
        }

        try {
            context.startActivity(alertIntent)
        } catch (_: Exception) {
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val act = intent.action ?: return
        if (
            act != Intent.ACTION_BOOT_COMPLETED &&
            act != "android.intent.action.QUICKBOOT_POWERON" &&
            act != Intent.ACTION_MY_PACKAGE_REPLACED
        ) return

        AlarmHelper.restorePendingAlarms(context)
        WebSyncScheduler.ensureScheduled(context)
    }
}

class AlarmAlertActivity : Activity() {
    private var reqCode: Int = 1001
    private var alarmId: String = ""
    private var shareUrl: String = ""
    private var webUrl: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
        @Suppress("DEPRECATION")
        window.addFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
        )
        handleOrRender(intent)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent != null) {
            setIntent(intent)
            handleOrRender(intent)
        }
    }

    private fun handleOrRender(src: Intent) {
        reqCode = src.getIntExtra(AlarmConstants.EXTRA_REQ_CODE, 1001)
        alarmId = src.getStringExtra(AlarmConstants.EXTRA_ID) ?: ""
        shareUrl = src.getStringExtra(AlarmConstants.EXTRA_SHARE_URL) ?: ""
        webUrl = src.getStringExtra(AlarmConstants.EXTRA_WEB_URL) ?: ""
        if (src.action == AlarmConstants.ACTION_OPEN_SIGNUP ||
            src.getBooleanExtra(AlarmConstants.EXTRA_DIRECT_OPEN, false)
        ) {
            stopAndClear()
            launchTargetAfterDismiss()
            return
        }
        renderIntent(src)
    }

    private fun dp(v: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics
    ).toInt()

    private fun pillBg(colorHex: String, radiusDp: Int): GradientDrawable {
        return GradientDrawable().apply {
            setColor(Color.parseColor(colorHex))
            cornerRadius = dp(radiusDp).toFloat()
        }
    }

    private fun renderIntent(src: Intent) {
        reqCode = src.getIntExtra(AlarmConstants.EXTRA_REQ_CODE, 1001)
        val isPreActivity = src.action == AlarmConstants.ACTION_PRE_ALARM_FIRE ||
            src.getBooleanExtra(AlarmConstants.EXTRA_IS_PRE_ACTIVITY, false)
        val title = src.getStringExtra(AlarmConstants.EXTRA_TITLE) ?: "到梦空间活动"
        val signupTime = src.getStringExtra(AlarmConstants.EXTRA_SIGNUP_TIME) ?: "请立即查看"
        val quota = src.getStringExtra(AlarmConstants.EXTRA_QUOTA) ?: "未获取"
        alarmId = src.getStringExtra(AlarmConstants.EXTRA_ID) ?: ""
        shareUrl = src.getStringExtra(AlarmConstants.EXTRA_SHARE_URL) ?: ""
        webUrl = src.getStringExtra(AlarmConstants.EXTRA_WEB_URL) ?: ""
        val warnText = src.getStringExtra(AlarmConstants.EXTRA_WARN_TEXT) ?: ""
        val location = src.getStringExtra(AlarmConstants.EXTRA_LOCATION) ?: ""
        val activityTime = src.getStringExtra(AlarmConstants.EXTRA_ACTIVITY_TIME) ?: ""
        val credits = src.getDoubleExtra(AlarmConstants.EXTRA_CREDITS, 0.0)

        val root = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0F172A"))
            isFillViewport = true
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(48), dp(24), dp(36))
        }

        val badge = TextView(this).apply {
            text = if (isPreActivity) "到梦空间 · 20分钟后开始签到" else "到梦空间 · 开抢闹钟"
            setTextColor(Color.parseColor(if (isPreActivity) "#6EE7B7" else "#93C5FD"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            background = pillBg(if (isPreActivity) "#065F46" else "#1E3A8A", 99)
            setPadding(dp(16), dp(6), dp(16), dp(6))
        }
        container.addView(badge, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(20) })

        val titleView = TextView(this).apply {
            text = title
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }
        container.addView(titleView, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(20) })

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = pillBg("#1E293B", 16)
            setPadding(dp(18), dp(18), dp(18), dp(18))
        }

        fun addInfoRow(label: String, value: String, colorHex: String = "#E2E8F0") {
            card.addView(TextView(this).apply {
                text = "$label：$value"
                setTextColor(Color.parseColor(colorHex))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setPadding(0, dp(4), 0, dp(4))
            })
        }

        if (isPreActivity) {
            if (activityTime.isNotEmpty()) addInfoRow("活动时间", activityTime, "#FDE047")
            addInfoRow("活动地点", location.ifEmpty { "请查看活动详情" }, "#6EE7B7")
            if (credits > 0.0) addInfoRow("预计学时", "+${ShareTextParser.formatCredits(credits)} 学时", "#93C5FD")
        } else {
            addInfoRow("报名时间", signupTime, "#FDE047")
            addInfoRow("报名名额", quota)
            if (credits > 0.0) addInfoRow("参与学时", "+${ShareTextParser.formatCredits(credits)} 学时", "#93C5FD")
            if (location.isNotEmpty()) addInfoRow("活动地点", location)
            if (warnText.isNotEmpty()) addInfoRow("提醒注意", warnText, "#FCA5A5")
        }

        container.addView(card, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(28) })

        val hasDirect = AlarmHelper.extractNumericActivityId(alarmId, shareUrl, webUrl).isNotEmpty() || shareUrl.isNotEmpty()
        val btnOpen = Button(this).apply {
            text = if (isPreActivity) {
                if (hasDirect) "停止提醒并直达活动" else "停止提醒并打开到梦"
            } else {
                if (hasDirect) "停止响铃并直达活动报名" else "停止响铃并打开到梦空间"
            }
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = Typeface.DEFAULT_BOLD
            isAllCaps = false
            background = pillBg("#2563EB", 14)
            setPadding(dp(16), dp(16), dp(16), dp(16))
            setOnClickListener {
                stopAndClear()
                launchTargetAfterDismiss()
            }
        }
        container.addView(btnOpen, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(14) })

        val btnStop = Button(this).apply {
            text = "仅关闭闹铃"
            setTextColor(Color.parseColor("#FECACA"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            isAllCaps = false
            background = pillBg("#7F1D1D", 14)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            setOnClickListener {
                stopAndClear()
                finish()
            }
        }
        container.addView(btnStop, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        root.addView(container)
        setContentView(root)
    }

    private fun stopAndClear() {
        AlarmAudioManager.stop()
        AlarmAudioManager.clearNotification(this, reqCode)
    }

    private fun launchTargetAfterDismiss() {
        val openNow = {
            AlarmHelper.openShareUrl(this, shareUrl, alarmId, webUrl)
            finish()
        }
        if (Build.VERSION.SDK_INT >= 26) {
            val km = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            if (km != null && km.isKeyguardLocked) {
                km.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
                    override fun onDismissSucceeded() { openNow() }
                    override fun onDismissError() { openNow() }
                    override fun onDismissCancelled() { finish() }
                })
                return
            }
        }
        openNow()
    }
}
