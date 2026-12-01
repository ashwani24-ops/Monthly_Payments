package com.ashwani.monthlypayments

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import org.json.JSONObject
import java.text.NumberFormat
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

object Reminders {
    const val ACTION_DAILY = "com.ashwani.monthlypayments.DAILY_CHECK"
    const val ACTION_MIDNIGHT = "com.ashwani.monthlypayments.MIDNIGHT"
    const val ACTION_PAID = "com.ashwani.monthlypayments.MARK_PAID"
    const val ACTION_SNOOZE = "com.ashwani.monthlypayments.SNOOZE"
    const val ACTION_SNOOZE_FIRE = "com.ashwani.monthlypayments.SNOOZE_FIRE"
    private const val CHANNEL = "payment_reminders"
    const val TAG = "item"
    private const val GROUP = "payments_due"
    private const val SUMMARY_ID = 1001
    private const val TEST_ID = 1002

    fun createChannel(ctx: Context) {
        val ch = NotificationChannel(CHANNEL, "Payment reminders", NotificationManager.IMPORTANCE_HIGH)
        ch.description = "Reminders for payments that are due or overdue"
        ctx.getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
    }

    fun canNotify(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return false
        return ctx.getSystemService(NotificationManager::class.java).areNotificationsEnabled()
    }

    private fun remindersOn(s: JSONObject?): Boolean = Store.settings(s).optBoolean("remindersOn", true)

    fun notifId(id: String, key: String): Int = "$id|$key".hashCode()

    /* ---------- alarms ---------- */

    private fun broadcast(ctx: Context, action: String, req: Int): PendingIntent =
        PendingIntent.getBroadcast(
            ctx, req,
            Intent(ctx, ReminderReceiver::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

    private fun nextAt(time: LocalTime): Long {
        var next = LocalDate.now().atTime(time)
        if (!next.isAfter(LocalDateTime.now())) next = next.plusDays(1)
        return next.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    }

    /** Daily reminder check at the user's time, plus a just-after-midnight refresh for the widget and backups. */
    fun reschedule(ctx: Context) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        val settings = Store.settings(Store.load(ctx))
        val time = try {
            LocalTime.parse(settings.optString("time", "09:00"))
        } catch (e: Exception) {
            LocalTime.of(9, 0)
        }
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, nextAt(time), broadcast(ctx, ACTION_DAILY, 1))
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, nextAt(LocalTime.of(0, 5)), broadcast(ctx, ACTION_MIDNIGHT, 2))
    }

    fun snooze(ctx: Context, id: String, key: String) {
        val i = Intent(ctx, ActionReceiver::class.java).setAction(ACTION_SNOOZE_FIRE)
            .setData(itemUri(id, key)).putExtra("id", id).putExtra("key", key)
        val pi = PendingIntent.getBroadcast(ctx, 0, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        ctx.getSystemService(AlarmManager::class.java)
            .setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + 60 * 60 * 1000L, pi)
    }

    /* ---------- what is due ---------- */

    /** Unpaid items whose reminder window has started: from N days before the due date until that month ends. */
    fun findDue(s: JSONObject, today: LocalDate): List<Store.Entry> =
        Store.schedule(s).filter { e ->
            val due = e.due ?: return@filter false
            e.lead >= 0 &&
                !Store.isPaid(s, e.id, e.key) &&
                !today.isBefore(due.minusDays(e.lead.toLong())) &&
                !today.isAfter(e.monthEnd)
        }.sortedBy { it.due }

    private val money: NumberFormat =
        NumberFormat.getNumberInstance(Locale("en", "IN")).apply { maximumFractionDigits = 2 }
    private val dayFmt = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)

    fun rupees(v: Double): String = "₹" + money.format(v)

    fun whenText(due: LocalDate?, today: LocalDate): String {
        if (due == null) return "no due date"
        val days = ChronoUnit.DAYS.between(today, due)
        return when {
            days < 0 -> "overdue since ${due.format(dayFmt)}"
            days == 0L -> "due today"
            days == 1L -> "due tomorrow"
            else -> "due ${due.format(dayFmt)}"
        }
    }

    private fun line(e: Store.Entry, today: LocalDate): String =
        (if (e.amount > 0 && !e.varies) "${e.name} · ${rupees(e.amount)}" else e.name) + " — " + whenText(e.due, today)

    /* ---------- posting ---------- */

    private fun openApp(ctx: Context): PendingIntent = PendingIntent.getActivity(
        ctx, 0,
        Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun itemUri(id: String, key: String): Uri = Uri.parse("payments://item/$id/$key")

    private fun actionIntent(ctx: Context, action: String, e: Store.Entry): PendingIntent {
        val i = Intent(ctx, ActionReceiver::class.java).setAction(action)
            .setData(itemUri(e.id, e.key))
            .putExtra("id", e.id).putExtra("key", e.key)
        return PendingIntent.getBroadcast(ctx, 0, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun postItem(ctx: Context, nm: NotificationManager, e: Store.Entry, today: LocalDate, grouped: Boolean) {
        val due = e.due
        val title = if (due != null && due.isBefore(today)) "${e.name} is overdue" else "${e.name} is ${whenText(due, today)}"
        val body = if (e.amount > 0 && !e.varies) "${rupees(e.amount)} · ${whenText(due, today)}"
                   else if (e.varies) "Amount varies · ${whenText(due, today)}" else whenText(due, today)
        val icon = Icon.createWithResource(ctx, R.drawable.ic_notification)
        val b = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(body)
            .setContentIntent(openApp(ctx))
            .setAutoCancel(true)
            .setColor(0xFF1E7F5C.toInt())
            .addAction(Notification.Action.Builder(icon, "Mark paid", actionIntent(ctx, ACTION_PAID, e)).build())
            .addAction(Notification.Action.Builder(icon, "Remind in 1 hour", actionIntent(ctx, ACTION_SNOOZE, e)).build())
        if (grouped) b.setGroup(GROUP).setGroupAlertBehavior(Notification.GROUP_ALERT_SUMMARY)
        nm.notify(TAG, notifId(e.id, e.key), b.build())
    }

    private fun postSummary(ctx: Context, nm: NotificationManager, due: List<Store.Entry>, today: LocalDate) {
        val overdue = due.count { it.due?.isBefore(today) == true }
        val title = if (overdue > 0) "${due.size} payments need attention ($overdue overdue)" else "${due.size} payments coming up"
        val style = Notification.InboxStyle()
        due.take(6).forEach { style.addLine(line(it, today)) }
        val n = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(due.joinToString(", ") { it.name })
            .setStyle(style)
            .setGroup(GROUP)
            .setGroupSummary(true)
            .setContentIntent(openApp(ctx))
            .setAutoCancel(true)
            .setColor(0xFF1E7F5C.toInt())
            .build()
        nm.notify(SUMMARY_ID, n)
    }

    /** One notification per due item, each with Mark paid / Remind in 1 hour buttons. */
    fun notifyDue(ctx: Context) {
        val s = Store.load(ctx) ?: return
        if (!remindersOn(s) || !canNotify(ctx)) return
        createChannel(ctx)
        val today = LocalDate.now()
        val due = findDue(s, today)
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val shown = due.take(8)
        shown.forEach { postItem(ctx, nm, it, today, shown.size > 1) }
        if (shown.size > 1) postSummary(ctx, nm, due, today) else nm.cancel(SUMMARY_ID)
        refreshActive(ctx)
    }

    /** Re-show one item after "Remind in 1 hour", if it still isn't paid. */
    fun notifyOne(ctx: Context, id: String, key: String) {
        val s = Store.load(ctx) ?: return
        if (!remindersOn(s) || !canNotify(ctx) || Store.isPaid(s, id, key)) return
        val e = Store.schedule(s).firstOrNull { it.id == id && it.key == key } ?: return
        createChannel(ctx)
        postItem(ctx, ctx.getSystemService(NotificationManager::class.java), e, LocalDate.now(), false)
    }

    /** Remove notifications for items that have been paid (or whose reminders were turned off). */
    fun refreshActive(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val s = Store.load(ctx)
        val keep: Set<Int> = if (s == null || !remindersOn(s)) emptySet()
            else Store.schedule(s).filter { !Store.isPaid(s, it.id, it.key) }.map { notifId(it.id, it.key) }.toSet()
        var left = 0
        for (sb in nm.activeNotifications) {
            if (sb.tag == TAG) {
                if (sb.id in keep) left++ else nm.cancel(TAG, sb.id)
            }
        }
        if (left < 2) nm.cancel(SUMMARY_ID)
    }

    fun notifyTest(ctx: Context) {
        if (!canNotify(ctx)) return
        createChannel(ctx)
        val s = Store.load(ctx)
        val due = if (s != null) findDue(s, LocalDate.now()) else emptyList()
        val body = if (due.isEmpty()) "Nothing is due right now. You’ll be reminded at your chosen time."
                   else "Right now: " + due.joinToString(", ") { it.name }
        val n = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Reminders are working")
            .setContentText(body)
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setContentIntent(openApp(ctx))
            .setAutoCancel(true)
            .setColor(0xFF1E7F5C.toInt())
            .build()
        ctx.getSystemService(NotificationManager::class.java).notify(TEST_ID, n)
    }
}
