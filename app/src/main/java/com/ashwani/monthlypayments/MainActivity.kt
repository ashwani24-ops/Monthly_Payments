package com.ashwani.monthlypayments

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import java.lang.ref.WeakReference

/** App lock uses the phone's own screen lock (fingerprint, face, PIN or pattern). */
object Lock {
    fun isOn(ctx: Context): Boolean = Store.prefs(ctx).getBoolean("lockOn", false)
    fun set(ctx: Context, on: Boolean) { Store.prefs(ctx).edit().putBoolean("lockOn", on).apply() }
    fun supported(ctx: Context): Boolean = ctx.getSystemService(KeyguardManager::class.java).isDeviceSecure
}

class MainActivity : Activity() {
    companion object {
        private var current: WeakReference<MainActivity>? = null
        private const val REQ_NOTIF = 7
        private const val REQ_STORAGE = 8
        private const val REQ_UNLOCK = 11
        private const val REQ_PICK = 12
        private const val GRACE_MS = 30_000L

        /** Called after "Mark paid" on a notification, so an open screen shows it straight away. */
        fun reloadIfOpen() {
            current?.get()?.let { a -> a.runOnUiThread { a.js("window.reloadFromNative && window.reloadFromNative()") } }
        }
    }

    private lateinit var web: WebView
    private lateinit var lockView: View
    private var unlocked = false
    private var authInProgress = false
    private var stoppedAt = 0L
    private var onAuthOk: (() -> Unit)? = null
    private var onAuthFail: (() -> Unit)? = null
    private var pendingBackup = false

    fun js(code: String) {
        if (::web.isInitialized) web.evaluateJavascript(code, null)
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        current = WeakReference(this)
        Reminders.createChannel(this)
        web = WebView(this)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = true
        }
        web.webViewClient = WebViewClient()
        web.webChromeClient = WebChromeClient()
        web.addJavascriptInterface(Bridge(), "Android")
        lockView = buildLockView()
        val root = FrameLayout(this)
        root.addView(web, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(lockView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(root)
        applyRecents()
        if (savedInstanceState != null) web.restoreState(savedInstanceState)
        else web.loadUrl("file:///android_asset/index.html")
        Reminders.reschedule(this)
    }

    override fun onStart() {
        super.onStart()
        if (!Lock.isOn(this)) {
            showLock(false)
            return
        }
        if (unlocked && stoppedAt > 0 && SystemClock.elapsedRealtime() - stoppedAt > GRACE_MS) unlocked = false
        if (!unlocked) {
            showLock(true)
            if (!authInProgress) unlock()
        }
    }

    override fun onResume() {
        super.onResume()
        if (!Lock.isOn(this) || unlocked) showLock(false)
        js("window.onAppResume && window.onAppResume()")
    }

    override fun onPause() {
        super.onPause()
        // Hide the payments in the recent-apps preview
        if (Lock.isOn(this)) showLock(true)
    }

    override fun onStop() {
        super.onStop()
        stoppedAt = SystemClock.elapsedRealtime()
        val app = applicationContext
        Thread { Backup.maybeAuto(app) }.start()
    }

    override fun onDestroy() {
        if (current?.get() === this) current = null
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        web.saveState(outState)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (lockView.visibility == View.VISIBLE) {
            finish()
            return
        }
        web.evaluateJavascript("window.handleBack ? window.handleBack() : false") { handled ->
            if (handled != "true") finish()
        }
    }

    /* ---------- app lock ---------- */

    private fun showLock(show: Boolean) {
        lockView.visibility = if (show) View.VISIBLE else View.GONE
    }

    private fun applyRecents() {
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(!Lock.isOn(this))
    }

    private fun unlock() {
        authenticate({
            unlocked = true
            showLock(false)
        }, { })
    }

    private fun buildLockView(): View {
        val ink = getColor(R.color.w_ink)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(getColor(R.color.bg))
            isClickable = true
            isFocusable = true
            visibility = View.GONE
        }
        val icon = TextView(this).apply {
            text = "🔒"
            textSize = 44f
            gravity = Gravity.CENTER
        }
        val title = TextView(this).apply {
            text = "Payments is locked"
            textSize = 20f
            setTextColor(ink)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(0, 24, 0, 40)
        }
        val button = Button(this).apply {
            text = "Unlock"
            setOnClickListener { if (!authInProgress) unlock() }
        }
        box.addView(icon)
        box.addView(title)
        box.addView(button)
        return box
    }

    @Suppress("DEPRECATION")
    private fun authenticate(ok: () -> Unit, fail: () -> Unit) {
        if (!Lock.supported(this)) {
            // Screen lock was removed from the phone: nothing to check against
            ok()
            return
        }
        authInProgress = true
        if (Build.VERSION.SDK_INT >= 30) {
            val prompt = BiometricPrompt.Builder(this)
                .setTitle("Unlock Payments")
                .setSubtitle("Use your fingerprint, face or screen lock")
                .setAllowedAuthenticators(
                    BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL
                )
                .build()
            prompt.authenticate(CancellationSignal(), mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                    authInProgress = false
                    ok()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                    authInProgress = false
                    fail()
                }
            })
        } else {
            val km = getSystemService(KeyguardManager::class.java)
            val intent = km.createConfirmDeviceCredentialIntent("Unlock Payments", "Use your screen lock to continue")
            if (intent == null) {
                authInProgress = false
                ok()
                return
            }
            onAuthOk = ok
            onAuthFail = fail
            startActivityForResult(intent, REQ_UNLOCK)
        }
    }

    /* ---------- results ---------- */

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            REQ_UNLOCK -> {
                authInProgress = false
                val ok = onAuthOk
                val fail = onAuthFail
                onAuthOk = null
                onAuthFail = null
                if (resultCode == RESULT_OK) ok?.invoke() else fail?.invoke()
            }
            REQ_PICK -> {
                val uri = data?.data
                if (resultCode != RESULT_OK || uri == null) return
                Thread {
                    val text = try {
                        contentResolver.openInputStream(uri)?.use { it.bufferedReader().readText() }
                    } catch (e: Exception) {
                        null
                    }
                    runOnUiThread {
                        if (text == null) js("window.onBackupPickFailed && window.onBackupPickFailed()")
                        else js("window.onBackupPicked && window.onBackupPicked(${JSONObject.quote(text)})")
                    }
                }.start()
            }
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        when (requestCode) {
            REQ_STORAGE -> if (pendingBackup) {
                pendingBackup = false
                if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) doBackup()
                else js("window.onBackupDone && window.onBackupDone('')")
            }
            else -> js("window.onAppResume && window.onAppResume()")
        }
    }

    private fun doBackup() {
        val app = applicationContext
        Thread {
            val name = Backup.write(app) ?: ""
            runOnUiThread { js("window.onBackupDone && window.onBackupDone(${JSONObject.quote(name)})") }
        }.start()
    }

    // First ask always shows the dialog; after a refusal Android only shows it once more
    private fun shouldAskAgain(): Boolean {
        val prefs = Store.prefs(this)
        val asked = prefs.getInt("permAsks", 0)
        if (asked == 0 || (Build.VERSION.SDK_INT >= 33 && shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS))) {
            prefs.edit().putInt("permAsks", asked + 1).apply()
            return true
        }
        return false
    }

    /* ---------- bridge for the screen ---------- */

    inner class Bridge {
        private val ctx: Context get() = this@MainActivity

        @JavascriptInterface
        fun loadData(): String = Store.raw(ctx) ?: ""

        /** The screen sends its full data after every change. */
        @JavascriptInterface
        fun syncData(json: String) {
            val app = applicationContext
            Store.save(app, json)
            Reminders.reschedule(app)
            Reminders.refreshActive(app)
            Widget.update(app)
        }

        @JavascriptInterface
        fun share(text: String) {
            runOnUiThread {
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, "Payments backup")
                    putExtra(Intent.EXTRA_TEXT, text)
                }
                startActivity(Intent.createChooser(send, "Save backup to…"))
            }
        }

        @JavascriptInterface
        fun notificationsAllowed(): Boolean = Reminders.canNotify(ctx)

        @JavascriptInterface
        fun requestNotifications() {
            runOnUiThread {
                if (Build.VERSION.SDK_INT >= 33 &&
                    checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
                    shouldAskAgain()
                ) {
                    requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIF)
                } else {
                    openNotificationSettings()
                }
            }
        }

        @JavascriptInterface
        fun openNotificationSettings() {
            runOnUiThread {
                startActivity(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                )
            }
        }

        @JavascriptInterface
        fun testNotification() = Reminders.notifyTest(ctx)

        @JavascriptInterface
        fun lockSupported(): Boolean = Lock.supported(ctx)

        @JavascriptInterface
        fun isLockOn(): Boolean = Lock.isOn(ctx)

        /** Turning the lock on or off needs one successful unlock first. */
        @JavascriptInterface
        fun setLock(on: Boolean) {
            runOnUiThread {
                if (on && !Lock.supported(ctx)) {
                    js("window.onLockChanged && window.onLockChanged(false)")
                    return@runOnUiThread
                }
                authenticate({
                    Lock.set(ctx, on)
                    unlocked = true
                    showLock(false)
                    applyRecents()
                    Widget.update(applicationContext)
                    js("window.onLockChanged && window.onLockChanged($on)")
                }, {
                    showLock(false)
                    js("window.onLockChanged && window.onLockChanged(${Lock.isOn(ctx)})")
                })
            }
        }

        @JavascriptInterface
        fun backupNow() {
            runOnUiThread {
                if (Build.VERSION.SDK_INT < 29 &&
                    checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
                ) {
                    pendingBackup = true
                    requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), REQ_STORAGE)
                } else {
                    doBackup()
                }
            }
        }

        @JavascriptInterface
        fun lastBackup(): String = Store.prefs(ctx).getString("lastBackup", "") ?: ""

        @JavascriptInterface
        fun pickBackupFile() {
            runOnUiThread {
                val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                try {
                    startActivityForResult(i, REQ_PICK)
                } catch (e: Exception) {
                    js("window.onBackupPickFailed && window.onBackupPickFailed()")
                }
            }
        }
    }
}
