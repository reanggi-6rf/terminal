package com.akbar.terminal

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

data class DebianPackageInfo(
  val name: String,
  val version: String,
  val architecture: String,
  val description: String,
)

data class ManagedToolSpec(
  val id: String,
  val displayName: String,
  val debianPackage: String,
  val commands: List<String>,
  val versionFlag: String,
)

sealed interface PackageInstallEvent {
  data class Preparing(val packageName: String) : PackageInstallEvent
  data class OutputLine(val text: String) : PackageInstallEvent
  data class Succeeded(val packageName: String) : PackageInstallEvent
  data class Failed(val packageName: String, val reason: String) : PackageInstallEvent
}

enum class AptOperation(val label: String, val requiresConsent: Boolean) {
  UPDATE("apt update", true),
  UPGRADE("apt upgrade", true),
  INSTALL("apt install", true),
  REMOVE("apt remove", true),
  SEARCH("apt search", false),
}

class PackageManager(private val rootfsDir: File) {

  val supportedTools: List<ManagedToolSpec> =
    listOf(
      ManagedToolSpec("python3", "Python 3", "python3", listOf("python3", "python"), "--version"),
      ManagedToolSpec("nodejs", "Node.js", "nodejs", listOf("node"), "-v"),
      ManagedToolSpec("git", "Git", "git", listOf("git"), "--version"),
      ManagedToolSpec("bash", "Bash", "bash", listOf("bash"), "--version"),
      ManagedToolSpec("nano", "Nano", "nano", listOf("nano"), "--version"),
      ManagedToolSpec("vim", "Vim", "vim", listOf("vim"), "--version"),
      ManagedToolSpec("curl", "Curl", "curl", listOf("curl"), "--version"),
      ManagedToolSpec("wget", "Wget", "wget", listOf("wget"), "--version"),
      ManagedToolSpec("openssh", "OpenSSH", "openssh-client", listOf("ssh"), "-V"),
      ManagedToolSpec("gcc", "GCC", "gcc", listOf("gcc", "cc"), "--version"),
    )

  fun listInstalledPackages(): List<DebianPackageInfo> {
    val statusFile = File(rootfsDir, "var/lib/dpkg/status")
    if (!statusFile.exists() || !statusFile.canRead()) return emptyList()
    val results = mutableListOf<DebianPackageInfo>()
    statusFile.readText().split("\n\n").forEach { block ->
      val fields = mutableMapOf<String, String>()
      block.lines().forEach { line ->
        val idx = line.indexOf(':')
        if (idx > 0 && !line.startsWith(" ")) {
          fields[line.substring(0, idx).trim()] = line.substring(idx + 1).trim()
        }
      }
      val name = fields["Package"]
      val status = fields["Status"] ?: ""
      if (!name.isNullOrBlank() && status.contains("installed")) {
        results.add(
          DebianPackageInfo(
            name = name,
            version = fields["Version"] ?: "-",
            architecture = fields["Architecture"] ?: "-",
            description = fields["Description"] ?: "",
          ),
        )
      }
    }
    return results.sortedBy { it.name.lowercase() }
  }

  fun sanitizePackageName(packageName: String): String {
    val safeName = packageName.trim().replace(Regex("[^a-zA-Z0-9._+-]"), "")
    require(safeName.isNotEmpty()) { "Nama paket tidak valid." }
    return safeName
  }

  fun buildAptCommand(operation: AptOperation, target: String = ""): String =
    when (operation) {
      AptOperation.UPDATE -> "apt-get update"
      AptOperation.UPGRADE -> "apt-get upgrade -y"
      AptOperation.INSTALL -> "apt-get update && apt-get install -y --no-install-recommends ${sanitizePackageName(target)}"
      AptOperation.REMOVE -> "apt-get remove -y ${sanitizePackageName(target)}"
      AptOperation.SEARCH -> "apt-cache search ${sanitizePackageName(target)}"
    }

  fun buildInstallCommand(packageName: String): String =
    buildAptCommand(AptOperation.INSTALL, packageName)

  /**
   * Executes a real Debian APT operation inside PRoot when PRoot and valid rootfs are present.
   * Requires explicit [userConfirmed] = true for update/upgrade/install/remove.
   */
  suspend fun runAptOperationViaProot(
    operation: AptOperation,
    target: String,
    userConfirmed: Boolean,
    prootCheck: ProotCheck,
    rootfsReport: RootfsReport,
    onEvent: (PackageInstallEvent) -> Unit,
  ): Result<Unit> = withContext(Dispatchers.IO) {
    val label = if (target.isBlank()) operation.label else "${operation.label} $target"
    if (operation.requiresConsent && !userConfirmed) {
      val reason = "Operasi dibatalkan: persetujuan pengguna diperlukan untuk menjalankan $label."
      onEvent(PackageInstallEvent.Failed(label, reason))
      return@withContext Result.failure(IllegalStateException(reason))
    }

    val shellCmd =
      runCatching { buildAptCommand(operation, target) }.getOrElse {
        val reason = it.message ?: "Argumen APT tidak valid."
        onEvent(PackageInstallEvent.Failed(label, reason))
        return@withContext Result.failure(it)
      }

    if (!prootCheck.installed || prootCheck.binaryPath == null) {
      val reason = "PRoot belum terpasang — tidak dapat menjalankan '$shellCmd'."
      onEvent(PackageInstallEvent.Failed(label, reason))
      return@withContext Result.failure(IllegalStateException(reason))
    }

    if (!rootfsReport.isValid) {
      val reason = "RootFS Debian belum terpasang atau tidak valid (hilang: ${rootfsReport.missingDirectories})."
      onEvent(PackageInstallEvent.Failed(label, reason))
      return@withContext Result.failure(IllegalStateException(reason))
    }

    onEvent(PackageInstallEvent.Preparing(label))
    val cmd =
      listOf(
        prootCheck.binaryPath,
        "--link2symlink",
        "-0",
        "-r",
        rootfsDir.absolutePath,
        "-b",
        "/dev",
        "-b",
        "/proc",
        "-b",
        "/sys",
        "-w",
        "/root",
        "/usr/bin/env",
        "DEBIAN_FRONTEND=noninteractive",
        "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
        "/bin/sh",
        "-c",
        shellCmd,
      )

    return@withContext try {
      val proc = ProcessBuilder(cmd).redirectErrorStream(true).start()
      proc.inputStream.bufferedReader().useLines { lines ->
        lines.forEach { line -> onEvent(PackageInstallEvent.OutputLine(line)) }
      }
      val finished = proc.waitFor(10, TimeUnit.MINUTES)
      if (!finished) {
        proc.destroyForcibly()
        val msg = "Operasi APT melebihi batas waktu."
        onEvent(PackageInstallEvent.Failed(label, msg))
        Result.failure(IllegalStateException(msg))
      } else if (proc.exitValue() == 0) {
        onEvent(PackageInstallEvent.Succeeded(label))
        Result.success(Unit)
      } else {
        val msg = "$label keluar dengan kode ${proc.exitValue()}"
        onEvent(PackageInstallEvent.Failed(label, msg))
        Result.failure(IllegalStateException(msg))
      }
    } catch (e: Exception) {
      val msg = e.message ?: "Error saat menjalankan PRoot/APT."
      onEvent(PackageInstallEvent.Failed(label, msg))
      Result.failure(e)
    }
  }

  suspend fun installPackageViaProot(
    packageName: String,
    userConfirmed: Boolean,
    prootCheck: ProotCheck,
    rootfsReport: RootfsReport,
    onEvent: (PackageInstallEvent) -> Unit,
  ): Result<Unit> =
    runAptOperationViaProot(AptOperation.INSTALL, packageName, userConfirmed, prootCheck, rootfsReport, onEvent)
}
