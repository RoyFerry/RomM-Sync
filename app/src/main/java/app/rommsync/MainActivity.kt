package app.rommsync

import android.content.Context
import android.os.Environment
import android.provider.DocumentsContract
import java.io.File
import android.content.pm.PackageManager
import android.app.UiModeManager
import android.content.res.Configuration
import android.os.Build
import android.widget.Toast
import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import kotlinx.coroutines.flow.MutableSharedFlow
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import app.rommsync.data.App
import app.rommsync.data.ThemeMode
import app.rommsync.ui.AppActions
import app.rommsync.ui.RommSyncRoot
import app.rommsync.ui.RommSyncTheme

class MainActivity : ComponentActivity() {
    private val storageAccess = mutableStateOf(false)
    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
    private val tabSteps = MutableSharedFlow<Int>(extraBufferCapacity = 8)
    private val sectionSteps = MutableSharedFlow<Int>(extraBufferCapacity = 8)
    private val triggers = Triggers { sectionSteps.tryEmit(it) }
    private var onFolder: ((String) -> Unit)? = null
    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val path = uri?.let { Folders.pathOf(this, it) }
        if (uri != null && path == null) say("Pick a folder on this device or its SD card")
        path?.let { p -> onFolder.orGone()?.invoke(p) }
        onFolder = null
    }

    private var onFile: ((Uri) -> Unit)? = null
    private val pickFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { onFile.orGone()?.invoke(it) }
        onFile = null
    }

    private var onFiles: ((List<Uri>) -> Unit)? = null
    private val pickFiles = registerForActivityResult(object : ActivityResultContracts.OpenMultipleDocuments() {
        /** Pictures are picked where screenshots are, not where the last files were. */
        override fun createIntent(context: Context, input: Array<String>): Intent = super.createIntent(context, input).apply {
            if (input.all { it.startsWith("image/") }) screenshots()?.let { putExtra(DocumentsContract.EXTRA_INITIAL_URI, it) }
        }
    }) { uris ->
        if (uris.isNotEmpty()) onFiles.orGone()?.invoke(uris)
        onFiles = null
    }

    /** The device's folder of screenshots, as the file picker calls it. */
    private fun screenshots(): Uri? = listOf("Pictures/Screenshots", "DCIM/Screenshots").firstOrNull { File(Environment.getExternalStorageDirectory(), it).isDirectory }
        ?.let { DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:$it") }

    /** What was to be done with what's picked. Android may have closed the app behind the picker, and that with it: then the user is told. */
    private fun <T> T?.orGone(): T? = also { if (it == null) say("Android closed the app. Pick it again.") }

    private fun say(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    private companion object {
        @Volatile var lastAutoSync = 0L
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        storageAccess.value = App.hasStorageAccess()
        // Once: whoever said no isn't asked again.
        val notifications = Manifest.permission.POST_NOTIFICATIONS
        if (savedInstanceState == null && Build.VERSION.SDK_INT >= 33 && checkSelfPermission(notifications) != PackageManager.PERMISSION_GRANTED && !shouldShowRequestPermissionRationale(notifications)) askNotifications.launch(notifications)
        val clear = android.graphics.Color.TRANSPARENT
        fun bars(dark: Boolean) = (if (dark) SystemBarStyle.dark(clear) else SystemBarStyle.light(clear, clear)).let { enableEdgeToEdge(it, it) }
        bars(isDark(App.settings.theme.value))
        val actions = AppActions(
            grantStorage = ::openStorageSettings,
            grantUsage = ::openUsageSettings,
            pickFolder = { cb -> onFolder = cb; runCatching { pickFolder.launch(null) } },
            pickFile = { cb -> onFile = cb; runCatching { pickFile.launch(arrayOf("*/*")) } },
            pickFiles = { type, cb -> onFiles = cb; runCatching { pickFiles.launch(arrayOf(type)) } },
            tabSteps = tabSteps,
            sectionSteps = sectionSteps,
        )
        // Android asks before it installs a game that's restored; only an app in front may show that.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                App.device.question.filterNotNull().collect { runCatching { startActivity(it) }.onFailure { App.device.couldNotAsk() }; App.device.question.value = null }
            }
        }
        setContent {
            val theme by App.settings.theme.collectAsStateWithLifecycle()
            // Read here, so that it's looked at again as Android's own changes.
            val system = isSystemInDarkTheme()
            val dark = if (theme == ThemeMode.AUTO) system else theme == ThemeMode.DARK
            LaunchedEffect(theme) { tellAndroid(theme) }
            LaunchedEffect(dark) { bars(dark) }
            RommSyncTheme(dark) {
                RommSyncRoot(storageAccess.value, actions)
            }
        }
    }

    private fun isDark(theme: ThemeMode) = when (theme) {
        ThemeMode.AUTO -> resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        else -> theme == ThemeMode.DARK
    }

    /** Has Android start the app in its own look too, from 12 on: what shows before the app has drawn anything is Android's. */
    private fun tellAndroid(theme: ThemeMode) {
        if (Build.VERSION.SDK_INT >= 31) getSystemService(UiModeManager::class.java).setApplicationNightMode(
            // Automatic follows Android's own setting, for an app.
            when (theme) { ThemeMode.AUTO -> UiModeManager.MODE_NIGHT_AUTO; ThemeMode.LIGHT -> UiModeManager.MODE_NIGHT_NO; ThemeMode.DARK -> UiModeManager.MODE_NIGHT_YES },
        )
    }

    /** L1 and R1 go through the tabs, L2 and R2 through the sections of a page. Taken here, they work whatever has the focus, and when nothing does; a menu or dialog, a window of its own, keeps them to itself. */
    @android.annotation.SuppressLint("RestrictedApi") // Activity's own; lint takes it for the library's.
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val by = when (event.keyCode) {
            KeyEvent.KEYCODE_BUTTON_L1 -> -1
            KeyEvent.KEYCODE_BUTTON_R1 -> 1
            KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_BUTTON_R2 -> {
                triggers.key(if (event.keyCode == KeyEvent.KEYCODE_BUTTON_L2) -1 else 1, event.action == KeyEvent.ACTION_DOWN)
                return true
            }
            else -> return super.dispatchKeyEvent(event)
        }
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) tabSteps.tryEmit(by)
        return true
    }

    /** Only looked at: the D-pad and sticks come this way too. */
    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.isFromSource(InputDevice.SOURCE_JOYSTICK) && event.action == MotionEvent.ACTION_MOVE) triggers.axes(
            maxOf(event.getAxisValue(MotionEvent.AXIS_LTRIGGER), event.getAxisValue(MotionEvent.AXIS_BRAKE)),
            maxOf(event.getAxisValue(MotionEvent.AXIS_RTRIGGER), event.getAxisValue(MotionEvent.AXIS_GAS)),
        )
        return super.dispatchGenericMotionEvent(event)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) triggers.release()
    }

    override fun onStart() {
        super.onStart()
        App.visible.value = true
        // Coming back picks the address (home or away), and syncs saves when that's on, so a play
        // session starts from the latest; not more than every few minutes, as switching apps on a
        // handheld is frequent.
        val now = System.currentTimeMillis()
        App.lookForUpdate(quiet = true)
        App.opening {
            if (!App.awaitSignIn()) return@opening
            runCatching { App.resolveAddress() }
            // Counted only once it can run: not before storage access is given.
            if (now - lastAutoSync > 5 * 60_000 && App.hasStorageAccess()) {
                lastAutoSync = now
                // A sync compares first, so another comparison is only needed when none was started.
                val syncing = runCatching { App.autoSync(resolve = false) }.getOrDefault(emptyList())
                if (syncing.isEmpty() && App.reachable() && !App.inDoubt() && App.settings.compared && App.hasStorageAccess() && App.remote.report.value == null) App.compare(quiet = true)
            }
        }
    }

    override fun onStop() {
        super.onStop()
        App.visible.value = false
    }

    override fun onResume() {
        super.onResume()
        // One may have been installed or removed meanwhile.
        App.refreshApps()
        storageAccess.value = App.hasStorageAccess()
    }

    private fun openUsageSettings() {
        val pages = listOf(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.parse("package:$packageName")), Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        if (pages.none { runCatching { startActivity(it) }.isSuccess }) say("Couldn't open the setting. Look for \"Usage access\" in Android's settings.")
    }

    private fun openStorageSettings() {
        val own = Uri.parse("package:$packageName")
        val pages = listOf(
            Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, own), Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, own),
        )
        if (pages.none { runCatching { startActivity(it) }.isSuccess }) say("Couldn't open the setting. Look for \"All files access\" in Android's settings.")
    }
}
