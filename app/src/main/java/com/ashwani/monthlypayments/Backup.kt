package com.ashwani.monthlypayments

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.provider.BaseColumns
import android.provider.MediaStore
import java.io.File
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** Writes a backup file into Downloads/PaymentsBackup, which survives uninstalling the app. */
object Backup {
    private const val DIR = "PaymentsBackup"
    private const val KEEP = 5

    private fun json(ctx: Context): String? {
        val s = Store.load(ctx) ?: return null
        if ((s.optJSONArray("items")?.length() ?: 0) == 0) return null
        s.remove("schedule")
        s.put("app", "monthly-payments").put("version", 3).put("savedAt", LocalDate.now().toString())
        return s.toString()
    }

    /** Returns the file name on success, or null. */
    fun write(ctx: Context): String? {
        val content = json(ctx) ?: return null
        val name = "payments-backup-${LocalDate.now()}.json"
        val ok = try {
            if (Build.VERSION.SDK_INT >= 29) writeMediaStore(ctx, name, content) else writeLegacy(ctx, name, content)
        } catch (e: Exception) {
            false
        }
        if (!ok) return null
        Store.prefs(ctx).edit().putString("lastBackup", LocalDate.now().toString()).apply()
        return name
    }

    /** Weekly, unless turned off in settings. */
    fun maybeAuto(ctx: Context) {
        val s = Store.load(ctx) ?: return
        if (!Store.settings(s).optBoolean("autoBackup", true)) return
        val last = Store.prefs(ctx).getString("lastBackup", null)
        val days = try {
            if (last == null) Long.MAX_VALUE else ChronoUnit.DAYS.between(LocalDate.parse(last), LocalDate.now())
        } catch (e: Exception) {
            Long.MAX_VALUE
        }
        if (days >= 7) write(ctx)
    }

    private fun writeMediaStore(ctx: Context, name: String, content: String): Boolean {
        val resolver = ctx.contentResolver
        val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val rel = Environment.DIRECTORY_DOWNLOADS + "/" + DIR + "/"
        // Replace today's file if we already wrote one
        try {
            resolver.delete(
                collection,
                "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND ${MediaStore.MediaColumns.RELATIVE_PATH}=?",
                arrayOf(name, rel)
            )
        } catch (e: Exception) { }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/json")
            put(MediaStore.MediaColumns.RELATIVE_PATH, rel)
        }
        val uri = resolver.insert(collection, values) ?: return false
        val out = resolver.openOutputStream(uri) ?: return false
        out.use { it.write(content.toByteArray(Charsets.UTF_8)) }
        // Keep only the newest few backups this app made
        try {
            resolver.query(
                collection, arrayOf(BaseColumns._ID),
                "${MediaStore.MediaColumns.RELATIVE_PATH}=?", arrayOf(rel),
                "${MediaStore.MediaColumns.DATE_ADDED} DESC"
            )?.use { c ->
                var n = 0
                while (c.moveToNext()) {
                    n++
                    if (n > KEEP) resolver.delete(ContentUris.withAppendedId(collection, c.getLong(0)), null, null)
                }
            }
        } catch (e: Exception) { }
        return true
    }

    @Suppress("DEPRECATION")
    private fun writeLegacy(ctx: Context, name: String, content: String): Boolean {
        if (ctx.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) return false
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), DIR)
        if (!dir.exists() && !dir.mkdirs()) return false
        File(dir, name).writeText(content, Charsets.UTF_8)
        dir.listFiles { f -> f.name.startsWith("payments-backup-") }
            ?.sortedByDescending { it.name }
            ?.drop(KEEP)
            ?.forEach { it.delete() }
        return true
    }
}
