package com.akbar.terminal

import android.content.Context
import android.os.Build
import android.os.Process
import android.os.StatFs
import java.io.File
import java.util.concurrent.TimeUnit

data class DiagnosticItem(
  val key: String,
  val title: String,
  val status: NativeCheckStatus,
  val detail: String,
)

data class ToolProbeEntry(
  val name: String,
  val command: String,
  val debianPackage: String,
  val installed: Boolean,
  val path: String?,
  val version: String?,
  val source: String?,
)

data class EnvironmentDiagnosticsReport(
  val androidRelease: String,
  val apiLevel: Int,
  val primaryAbi: String,
  val supportedAbis: String,
  val uid: Int,
  val isNonRoot: Boolean,
  val shellPath: String?,
  val pythonPtyAvailable: Boolean,
  val scriptPtyAvailable: Boolean,
  val nativeStack: NativeStackSnapshot,
  val proot: ProotCheck,
  val rootfs: RootfsReport,
  val installedPackageCount: Int,
  val freeBytes: Long,
  val totalBytes: Long,
  val tools: List<ToolProbeEntry>,
  val matrix12: List<DiagnosticItem>,
)

class Diagnostics(
  private val context: Context,
  private val linuxManager: LinuxManager,
  private val packageManager: PackageManager,
) {
  fun collect(activeSessionCount: Int = 0): EnvironmentDiagnosticsReport {
    val stat = StatFs(context.filesDir.absolutePath)
    val pathDirs =
      (System.getenv("PATH") ?: "/system/bin:/system/xbin:/usr/local/bin:/usr/bin:/bin")
        .split(":")
        .filter { it.isNotBlank() }
        .map { File(it) }

    val nativeStack = linuxManager.nativeLibraryManager.inspectStack()
    val proot = linuxManager.checkProot()
    val rootfs = linuxManager.verifyRootfs()
    val rootfsDirs =
      if (rootfs.exists) listOf("usr/bin", "bin", "usr/local/bin").map { File(linuxManager.rootfsBaseDir, it) }
      else emptyList()

    val probedTools =
      packageManager.supportedTools.map { spec ->
        var foundFile: File? = null
        var cmdUsed = spec.commands.first()
        var sourceLabel: String? = null
        for (cmd in spec.commands) {
          val sysHit = pathDirs.map { File(it, cmd) }.firstOrNull { it.exists() && it.canExecute() }
          if (sysHit != null) {
            foundFile = sysHit
            cmdUsed = cmd
            sourceLabel = "Sistem / PATH"
            break
          }
        }
        if (foundFile == null) {
          for (cmd in spec.commands) {
            val rfHit = rootfsDirs.map { File(it, cmd) }.firstOrNull { it.exists() }
            if (rfHit != null) {
              foundFile = rfHit
              cmdUsed = cmd
              sourceLabel = "RootFS Debian (butuh PRoot)"
              break
            }
          }
        }
        val version =
          if (sourceLabel == "Sistem / PATH" && foundFile != null) {
            queryVersion(foundFile.absolutePath, spec.versionFlag)
          } else null
        ToolProbeEntry(
          name = spec.displayName,
          command = cmdUsed,
          debianPackage = spec.debianPackage,
          installed = sourceLabel == "Sistem / PATH",
          path = foundFile?.absolutePath,
          version = version,
          source = sourceLabel,
        )
      }

    val python3Path = ShellManager.findExecutable("python3")
    val pythonPty =
      python3Path != null &&
        runCatching {
          val p = ProcessBuilder(python3Path, "-c", "import pty").start()
          p.waitFor(2, TimeUnit.SECONDS) && p.exitValue() == 0
        }.getOrDefault(false)
    val scriptPty = ShellManager.findExecutable("script") != null
    val shellPath = ShellManager.findAvailableShell()

    val rootfsStatus =
      when {
        rootfs.exists && rootfs.isValid -> NativeCheckStatus.READY
        rootfs.exists && rootfs.fileCount > 0 -> NativeCheckStatus.ERROR
        else -> NativeCheckStatus.NOT_INSTALLED
      }
    val startupStatus =
      when {
        nativeStack.prootBinaryReport.status == NativeCheckStatus.READY && rootfsStatus == NativeCheckStatus.READY ->
          NativeCheckStatus.READY
        nativeStack.prootBinaryReport.status == NativeCheckStatus.ERROR || rootfsStatus == NativeCheckStatus.ERROR ->
          NativeCheckStatus.ERROR
        else -> NativeCheckStatus.NOT_INSTALLED
      }
    val hasApt =
      File(linuxManager.rootfsBaseDir, "usr/bin/apt").exists() ||
        File(linuxManager.rootfsBaseDir, "usr/bin/apt-get").exists()
    val aptStatus =
      if (hasApt && startupStatus == NativeCheckStatus.READY) NativeCheckStatus.READY else NativeCheckStatus.NOT_INSTALLED

    fun toolEntry(key: String, title: String, pkgId: String): DiagnosticItem {
      val entry = probedTools.firstOrNull { it.debianPackage == pkgId }
      return when {
        entry?.installed == true -> DiagnosticItem(key, title, NativeCheckStatus.READY, entry.version ?: entry.path ?: "OK")
        entry?.source != null -> DiagnosticItem(key, title, NativeCheckStatus.NOT_INSTALLED, "Ada di rootfs, butuh PRoot")
        else -> DiagnosticItem(key, title, NativeCheckStatus.NOT_INSTALLED, "Tidak ditemukan")
      }
    }

    val matrix12 =
      listOf(
        DiagnosticItem("native_pty", "Native PTY", nativeStack.nativePtyStatus, nativeStack.nativePtyDetail),
        DiagnosticItem("jni", "JNI", nativeStack.jniStatus, nativeStack.jniDetail),
        DiagnosticItem("proot_binary", "PRoot binary", nativeStack.prootBinaryReport.status, nativeStack.prootBinaryReport.detail),
        DiagnosticItem("proot_version", "PRoot version", nativeStack.prootVersionStatus, nativeStack.prootVersionOutput ?: nativeStack.prootVersionDetail),
        DiagnosticItem("arm64", "ARM64 compatibility", nativeStack.arm64Status, nativeStack.arm64Detail),
        DiagnosticItem("debian_rootfs", "Debian rootfs", rootfsStatus, if (rootfs.isValid) "Valid" else "Belum terpasang/lengkap"),
        DiagnosticItem("debian_startup", "Debian startup", startupStatus, if (startupStatus == NativeCheckStatus.READY) "Siap" else "Memerlukan PRoot + Debian rootfs"),
        DiagnosticItem("apt", "APT availability", aptStatus, if (aptStatus == NativeCheckStatus.READY) "APT siap" else "Memerlukan Debian rootfs + PRoot"),
        toolEntry("python", "Python", "python3"),
        toolEntry("nodejs", "Node.js", "nodejs"),
        toolEntry("git", "Git", "git"),
        DiagnosticItem(
          "shell_session",
          "Shell session",
          if (shellPath != null) NativeCheckStatus.READY else NativeCheckStatus.NOT_INSTALLED,
          shellPath?.let { "$it ($activeSessionCount sesi aktif)" } ?: "Shell lokal tidak ditemukan",
        ),
      )

    val uid = Process.myUid()
    return EnvironmentDiagnosticsReport(
      androidRelease = Build.VERSION.RELEASE ?: "unknown",
      apiLevel = Build.VERSION.SDK_INT,
      primaryAbi = Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown",
      supportedAbis = Build.SUPPORTED_ABIS.joinToString(", "),
      uid = uid,
      isNonRoot = uid != 0,
      shellPath = shellPath,
      pythonPtyAvailable = pythonPty,
      scriptPtyAvailable = scriptPty,
      nativeStack = nativeStack,
      proot = proot,
      rootfs = rootfs,
      installedPackageCount = packageManager.listInstalledPackages().size,
      freeBytes = stat.availableBytes,
      totalBytes = stat.totalBytes,
      tools = probedTools,
      matrix12 = matrix12,
    )
  }

  private fun queryVersion(binaryPath: String, flag: String): String? {
    return try {
      val proc = ProcessBuilder(binaryPath, flag).redirectErrorStream(true).start()
      if (!proc.waitFor(2, TimeUnit.SECONDS)) {
        proc.destroyForcibly()
        return null
      }
      proc.inputStream.bufferedReader().readLines().firstOrNull { it.isNotBlank() }?.trim()?.take(80)
    } catch (_: Exception) {
      null
    }
  }
}
