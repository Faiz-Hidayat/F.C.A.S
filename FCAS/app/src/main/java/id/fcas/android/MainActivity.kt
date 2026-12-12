package id.fcas.android

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.collectAsStateWithLifecycle

class MainActivity : ComponentActivity() {
    private val model get() = (application as FcasApplication).session

    private val openImage = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(model::openImage)
    }
    private val openBook = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(model::importBook)
    }
    private val openPgn = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(model::openPgn)
    }
    private val projection = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val token = result.data ?: return@registerForActivityResult
            runCatching { startForegroundService(CaptureService.intent(this, token)) }
                .onSuccess { model.report("Tampilkan papan sumber, lalu kembali ke F.C.A.S.") }
                .onFailure { model.report("Android gagal memulai tangkapan layar. Coba lagi.") }
        } else model.report("Pemilihan aplikasi sumber dibatalkan.")
    }
    private val notification = registerForActivityResult(ActivityResultContracts.RequestPermission()) { launchProjection() }
    private val overlayPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val allowed = Settings.canDrawOverlays(this)
        model.refreshOverlayPermission()
        model.configure { settings -> settings.copy(overlay = allowed) }
        if (!allowed) model.report("Izinkan F.C.A.S. Preview tampil di atas aplikasi lain untuk mengaktifkan panel.")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        setContent {
            val state by model.state.collectAsStateWithLifecycle()
            val session by model.capture.collectAsStateWithLifecycle()
            MaterialTheme(colorScheme = COLORS) {
                FcasScreen(state, session, model, { openImage.launch(arrayOf("image/*")) },
                    { openBook.launch(arrayOf("*/*")) }, { openPgn.launch(arrayOf("*/*")) }, ::requestProjection, ::setOverlay)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        model.activityVisibility(true)
    }

    override fun onResume() {
        super.onResume()
        model.refreshOverlayPermission()
    }

    override fun onStop() {
        model.activityVisibility(false)
        super.onStop()
    }

    private fun setOverlay(enabled: Boolean) {
        if (!enabled || Settings.canDrawOverlays(this)) {
            model.refreshOverlayPermission()
            model.configure { it.copy(overlay = enabled) }
        } else {
            val manage = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            runCatching { overlayPermission.launch(manage) }.onFailure {
                model.report("Buka pengaturan Android untuk mengizinkan F.C.A.S. Preview tampil di atas aplikasi lain.")
            }
        }
    }

    private fun requestProjection() {
        val preferences = getPreferences(MODE_PRIVATE)
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            !preferences.getBoolean("notification-requested", false)
        ) {
            preferences.edit().putBoolean("notification-requested", true).apply()
            notification.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else launchProjection()
    }

    private fun launchProjection() {
        val manager = getSystemService(MediaProjectionManager::class.java)
        projection.launch(manager.createScreenCaptureIntent())
    }

    companion object {
        private val COLORS = darkColorScheme(
            primary = Color(0xffd0e69b), onPrimary = Color(0xff243312),
            background = Color(0xff131915), onBackground = Color(0xffedf4e7),
            surface = Color(0xff1d271f), onSurface = Color(0xffedf4e7),
            surfaceVariant = Color(0xff2a392d), onSurfaceVariant = Color(0xffb9c9b7),
            outline = Color(0xff7c907e), error = Color(0xffffb4a3)
        )
    }
}
