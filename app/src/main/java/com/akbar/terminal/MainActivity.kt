package com.akbar.terminal

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import java.io.File

class MainActivity : ComponentActivity() {
    companion object {
    private var sharedSession: TerminalSession? = null
  }

  private lateinit var session: TerminalSession
  private lateinit var linuxManager: LinuxManager
  private lateinit var packageManager: PackageManager
  private lateinit var fileManager: FileManager
  private lateinit var diagnostics: Diagnostics

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
            requestPermissions(arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE, android.Manifest.permission.WRITE_EXTERNAL_STORAGE), 1)
            if (android.os.Build.VERSION.SDK_INT >= 30 && !android.os.Environment.isExternalStorageManager()) {
            try {
                startActivity(android.content.Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, android.net.Uri.parse("package:" + packageName)))
            } catch (e: Exception) {
            }
        }
    enableEdgeToEdge(
      statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
      navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
    )

    val homeDir = File(filesDir, "home").apply { mkdirs() }
    val tempDir = File(cacheDir, "shell_tmp").apply { mkdirs() }

    linuxManager = LinuxManager(applicationContext)
        // ensureDebian
        lifecycleScope.launch {
            val bash = java.io.File(filesDir, "linux/debian-arm64/rootfs/bin/bash")
            if (!bash.exists()) {
                android.widget.Toast.makeText(this@MainActivity, "Mengunduh Debian, tunggu...", android.widget.Toast.LENGTH_LONG).show()
                val r = linuxManager.downloadAndInstallWithConsent(
                    archiveUrl = "https://images.linuxcontainers.org/images/debian/bookworm/arm64/default/20261231_05:24/rootfs.tar.xz",
                    userConfirmed = true
                ) { }
                val msg = if (r.isSuccess) "Debian terpasang" else "Gagal: " + r.exceptionOrNull()?.message
                android.widget.Toast.makeText(this@MainActivity, msg, android.widget.Toast.LENGTH_LONG).show()
            }
        }
    packageManager = PackageManager(linuxManager.rootfsBaseDir)
    fileManager = FileManager(homeDir)
    diagnostics = Diagnostics(applicationContext, linuxManager, packageManager)
    session = sharedSession ?: TerminalSession(homeDir = homeDir, tempDir = tempDir, initialCommand = try {
            if (java.io.File(filesDir, "linux/debian-arm64/rootfs/bin/bash").exists())
                linuxManager.buildDebianStartupCommand()
                    ?.joinToString(" ") { "'" + it.replace("'", "'\\''") + "'" }
            else null
        } catch (_: Exception) { null }).also {
  it.start()
  sharedSession = it
}

    setContent {
      MaterialTheme(colorScheme = darkColorScheme()) {
        TerminalView(session = session)
      }
    }
  }

  override fun onDestroy() {
  super.onDestroy()
  if (isFinishing && ::session.isInitialized) {
    session.close()
    sharedSession = null
  }
}
}
