package com.ashwani.monthlypayments

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.TextStyle
import java.util.Locale

class PaymentsWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        appWidgetManager.updateAppWidget(appWidgetIds, Widget.build(context))
    }
}

object Widget {
    fun update(ctx: Context) {
        try {
            val mgr = AppWidgetManager.getInstance(ctx) ?: return
            val ids = mgr.getAppWidgetIds(ComponentName(ctx, PaymentsWidget::class.java))
            if (ids != null && ids.isNotEmpty()) mgr.updateAppWidget(ids, build(ctx))
        } catch (e: Exception) { }
    }

    fun build(ctx: Context): RemoteViews {
        val v = RemoteViews(ctx.packageName, R.layout.widget_payments)
        val today = LocalDate.now()
        val ym = YearMonth.from(today)
        val key = ym.toString()
        val lines = intArrayOf(R.id.w_line1, R.id.w_line2, R.id.w_line3)
        lines.forEach { v.setViewVisibility(it, View.GONE) }
        v.setTextViewText(R.id.w_title, "Payments · " + ym.month.getDisplayName(TextStyle.FULL, Locale.ENGLISH))
        v.setTextColor(R.id.w_sub, ctx.getColor(R.color.w_muted))

        val s = Store.load(ctx)
        // With app lock on, the widget shows counts only, no names or amounts
        val hidden = Lock.isOn(ctx)
        if (s == null) {
            v.setTextViewText(R.id.w_big, "No payments yet")
            v.setTextViewText(R.id.w_sub, "Tap to add your first one")
        } else {
            val month = Store.schedule(s).filter { it.key == key }
            val unpaid = month.filter { !Store.isPaid(s, it.id, it.key) }
                .sortedBy { it.due ?: LocalDate.MAX }
            when {
                month.isEmpty() -> {
                    v.setTextViewText(R.id.w_big, "Nothing due")
                    v.setTextViewText(R.id.w_sub, "this month")
                }
                unpaid.isEmpty() -> {
                    v.setTextViewText(R.id.w_big, "All paid ✓")
                    v.setTextViewText(R.id.w_sub, "${month.size} of ${month.size} done this month")
                }
                else -> {
                    val overdue = unpaid.count { it.due?.isBefore(today) == true }
                    val remaining = unpaid.sumOf { it.amount }
                    v.setTextViewText(R.id.w_big, "${unpaid.size} to pay")
                    val parts = ArrayList<String>()
                    if (overdue > 0) parts.add("$overdue overdue")
                    if (!hidden && remaining > 0) parts.add("${Reminders.rupees(remaining)} left")
                    if (parts.isEmpty()) parts.add("${month.size - unpaid.size} of ${month.size} paid")
                    v.setTextViewText(R.id.w_sub, parts.joinToString(" · "))
                    if (overdue > 0) v.setTextColor(R.id.w_sub, ctx.getColor(R.color.w_late))
                    if (!hidden) {
                        unpaid.take(lines.size).forEachIndexed { i, e ->
                            val amt = if (e.amount > 0 && !e.varies) " · ${Reminders.rupees(e.amount)}" else ""
                            v.setTextViewText(lines[i], "${e.name} — ${Reminders.whenText(e.due, today)}$amt")
                            v.setViewVisibility(lines[i], View.VISIBLE)
                        }
                    }
                }
            }
        }
        val open = PendingIntent.getActivity(
            ctx, 0,
            Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        v.setOnClickPendingIntent(R.id.w_root, open)
        return v
    }
}
