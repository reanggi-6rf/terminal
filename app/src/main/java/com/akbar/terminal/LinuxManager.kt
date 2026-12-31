package com.akbar.terminal

import android.content.Context
import android.system.Os
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import org.tukaani.xz.XZInputStream
import java.io.InputStream

data class ProotCheck(
  val installed: Boolean,
  val binaryPath: String?,
  val note: String,
)

data class RootfsReport(
  val distroId: String,
  val arch: String,
  val exists: Boolean,
  val isValid: Boolean,
  val missingDirectories: List<String>,
  val fileCount: Int,
  val totalBytes: Long,
  val osReleasePretty: String?,
)

sealed interface LinuxInstallProgress {
  data class Downloading(val downloadedBytes: Long, val totalBytes: Long, val percent: Int) : LinuxInstallProgress
  data class Verifying(val message: String) : LinuxInstallProgress
  data class Extracting(val filesExtracted: Int) : LinuxInstallProgress
  data class Completed(val report: RootfsReport, val sha256: String) : LinuxInstallProgress
  data class Failed(val errorMessage: String) : LinuxInstallProgress
}

data class DistroProfile(
  val id: String,
  val displayName: String,
  val version: String,
  val officialSourceInfo: String,
  val defaultUrlForArch: (String) -> String?,
)

/**
 * Manages Debian/Linux ARM64 rootfs with explicit user-consent download gate,
 * SHA-256 verification, safe extraction (Zip-Slip protection), integrity checks,
 * and repair support. Never downloads anything automatically without consent.
 */
class LinuxManager(private val context: Context) {

  val rootfsBaseDir: File = File(context.filesDir, "linux/debian-arm64/rootfs").apply { mkdirs() }
  val downloadsDir: File = File(context.filesDir, "linux/downloads").apply { mkdirs() }

  @Volatile
  private var cancelRequested = false

  val deviceAbi: String
    get() = Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown"

  val linuxArch: String
    get() =
      when (deviceAbi) {
        "arm64-v8a" -> "arm64"
        "armeabi-v7a", "armeabi" -> "armhf"
        "x86_64" -> "amd64"
        else -> "arm64"
      }

  val debianProfile =
    DistroProfile(
      id = "debian-12",
      displayName = "Debian",
      version = "12 (Bookworm)",
      officialSourceInfo = "Official LXC / Debian Bookworm images (images.linuxcontainers.org / cloud.debian.org)",
      defaultUrlForArch = { arch ->
        if (arch in listOf("arm64", "armhf", "amd64")) {
          "https://images.linuxcontainers.org/images/debian/bookworm/$arch/default/20261231_05:24/rootfs.tar.xz"
        } else null
      },
    )

  fun cancelOperation() {
    cancelRequested = true
  }

  val nativeLibraryManager: NativeLibraryManager = NativeLibraryManager(context)

  fun checkProot(): ProotCheck {
    val stack = nativeLibraryManager.inspectStack()
    val found = stack.prootBinaryReport.file?.takeIf { stack.prootBinaryReport.status == NativeCheckStatus.READY }
    return if (found != null) {
      ProotCheck(true, found.absolutePath, "PRoot terdeteksi di nativeLibraryDir (${stack.prootBinaryReport.elfMachineLabel}).")
    } else {
      val wxNote =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
          "Android 10+ membatasi eksekusi biner dari folder data (SELinux W^X); PRoot harus dibundel di jniLibs/arm64-v8a (nativeLibraryDir)."
        } else {
          "Binary libproot.so belum ditemukan di nativeLibraryDir."
        }
      ProotCheck(false, null, "PRoot belum terpasang. $wxNote")
    }
  }

  fun buildDebianStartupCommand(
    command: List<String> = emptyList(),
    userHome: String = "/root",
    workDir: String = "/root",
    term: String = "xterm-256color",
  ): List<String>? {
    ensureLinuxDirectories(rootfsBaseDir)
    val tmpDir = File(context.cacheDir, "debian_tmp").apply { mkdirs() }
    return nativeLibraryManager.buildDebianStartCommand(
      rootfsDir = rootfsBaseDir,
      tempDir = tmpDir,
      command = command,
      userHome = userHome,
      workDir = workDir,
      term = term,
    )
  }

  fun buildDebianProotEnv(): Map<String, String> {
    val tmpDir = File(context.cacheDir, "debian_tmp").apply { mkdirs() }
    return nativeLibraryManager.buildProotEnv(tmpDir)
  }

  fun verifyRootfs(targetDir: File = rootfsBaseDir): RootfsReport {
    if (!targetDir.exists()) {
      return RootfsReport(debianProfile.id, linuxArch, false, false, listOf("bin", "etc", "usr", "var"), 0, 0L, null)
    }
    val required = listOf("bin", "etc", "usr", "var")
    val missing = required.filter { !File(targetDir, it).exists() }
    var count = 0
    var bytes = 0L
    targetDir.walkTopDown().maxDepth(6).forEach { f ->
      if (f.isFile) {
        count++
        bytes += f.length()
      }
    }
    val osPretty =
      File(targetDir, "etc/os-release").takeIf { it.exists() && it.canRead() }?.let { file ->
        runCatching {
          file.readLines().firstOrNull { it.startsWith("PRETTY_NAME=") }?.substringAfter("PRETTY_NAME=")?.trim('"')
        }.getOrNull()
      }
    return RootfsReport(
      distroId = debianProfile.id,
      arch = linuxArch,
      exists = true,
      isValid = missing.isEmpty() && count > 10,
      missingDirectories = missing,
      fileCount = count,
      totalBytes = bytes,
      osReleasePretty = osPretty,
    )
  }

  /**
   * Downloads and installs a rootfs .tar.gz archive from an official HTTPS URL.
   * STRICTLY requires explicit [userConfirmed] = true.
   */
  suspend fun downloadAndInstallWithConsent(
    archiveUrl: String,
    userConfirmed: Boolean,
    expectedSha256: String? = null,
    targetDir: File = rootfsBaseDir,
    onProgress: (LinuxInstallProgress) -> Unit,
  ): Result<RootfsReport> = withContext(Dispatchers.IO) {
    if (!userConfirmed) {
      val msg = "Unduhan dibatalkan: persetujuan pengguna wajib diberikan sebelum mengunduh root filesystem."
      onProgress(LinuxInstallProgress.Failed(msg))
      return@withContext Result.failure(IllegalStateException(msg))
    }
    if (!archiveUrl.startsWith("https://", ignoreCase = true)) {
      val msg = "URL harus menggunakan protokol HTTPS resmi."
      onProgress(LinuxInstallProgress.Failed(msg))
      return@withContext Result.failure(IllegalArgumentException(msg))
    }

    cancelRequested = false
    val archive = File(downloadsDir, "${debianProfile.id}-$linuxArch.tar.gz")

    return@withContext runCatching {
      val conn = (URL(archiveUrl).openConnection() as HttpURLConnection).apply {
        connectTimeout = 20_000
        readTimeout = 45_000
        instanceFollowRedirects = true
      }
      val code = conn.responseCode
      if (code !in 200..299) {
        conn.disconnect()
        throw IllegalStateException("Server mengembalikan HTTP $code")
      }
      val total = conn.contentLengthLong
      var downloaded = 0L
      val buf = ByteArray(16 * 1024)
      conn.inputStream.use { input ->
        FileOutputStream(archive).use { output ->
          while (true) {
            if (cancelRequested) throw InterruptedException("Unduhan dibatalkan pengguna.")
            val read = input.read(buf)
            if (read < 0) break
            output.write(buf, 0, read)
            downloaded += read
            val pct = if (total > 0) ((downloaded * 100) / total).toInt().coerceIn(0, 99) else 0
            onProgress(LinuxInstallProgress.Downloading(downloaded, total, pct))
          }
        }
      }
      conn.disconnect()

      onProgress(LinuxInstallProgress.Verifying("Memverifikasi SHA-256 arsip…"))
      val actualSha = sha256(archive)
      if (!expectedSha256.isNullOrBlank() && !actualSha.equals(expectedSha256.trim(), ignoreCase = true)) {
        throw SecurityException("Checksum SHA-256 tidak cocok! Diharapkan=$expectedSha256, Aktual=$actualSha")
      }

      val extractedCount = extractLocalTarGz(archive, targetDir) { count ->
        onProgress(LinuxInstallProgress.Extracting(count))
      }
      ensureLinuxDirectories(targetDir)
      val report = verifyRootfs(targetDir)
      if (!report.isValid) {
        throw IllegalStateException("RootFS tidak valid setelah ekstraksi ($extractedCount berkas, hilang: ${report.missingDirectories}).")
      }
      onProgress(LinuxInstallProgress.Completed(report, actualSha))
      report
    }.onFailure { err ->
      onProgress(LinuxInstallProgress.Failed(err.message ?: "Gagal memasang Linux."))
    }
  }

  /**
   * Repairs missing core FHS directories and DNS config, or re-extracts cached archive if present.
   */
  suspend fun repairInstallation(targetDir: File = rootfsBaseDir): Result<RootfsReport> = withContext(Dispatchers.IO) {
    runCatching {
      val cached = File(downloadsDir, "${debianProfile.id}-$linuxArch.tar.gz")
      val before = verifyRootfs(targetDir)
      if (!before.isValid && cached.exists() && cached.length() > 1024L) {
        extractLocalTarGz(cached, targetDir)
      }
      ensureLinuxDirectories(targetDir)
      verifyRootfs(targetDir)
    }
  }

  /**
   * Safely extracts a local .tar.gz archive into [destinationDir] with Zip-Slip protection.
   */
  fun extractLocalTarGz(
    archiveFile: File,
    destinationDir: File = rootfsBaseDir,
    onExtracted: (Int) -> Unit = {},
  ): Int {
    require(archiveFile.exists() && archiveFile.isFile) { "Arsip .tar.gz tidak ditemukan." }
    if (!destinationDir.exists()) destinationDir.mkdirs()
    val canonicalRoot = destinationDir.canonicalFile
    val header = ByteArray(512)
    val buffer = ByteArray(8192)
    var extracted = 0

    XZInputStream(BufferedInputStream(FileInputStream(archiveFile), 16 * 1024)).use { gzip ->
      while (true) {
        if (cancelRequested) throw InterruptedException("Ekstraksi dibatalkan.")
        if (readFully(gzip, header) < 512) break
        if (header.all { it.toInt() == 0 }) break
        val name = readString(header, 0, 100).removePrefix("./").trimStart('/')
        val size = parseOctal(header, 124, 12)
        val type = header[156].toInt().toChar()

        if (name.isNotEmpty() && name != ".") {
          val out = File(canonicalRoot, name).canonicalFile
          if (out.path.startsWith(canonicalRoot.path + File.separator)) {
            if (type == '2' || type == '1') {
                val link = String(header, 157, 100).trim('\u0000', ' ')
                out.parentFile?.mkdirs()
                if (out.exists() || java.nio.file.Files.isSymbolicLink(out.toPath())) out.deleteRecursively()
                try {
                    if (type == '2') Os.symlink(link, out.absolutePath)
                    else { val src = File(out.parentFile, link); if (src.exists()) src.copyTo(out) }
                } catch (e: Exception) { }
                skipPadded(gzip, size)
                continue
            }
            if (type == '5') {
              out.mkdirs()
              skipPadded(gzip, size)
              continue
            }
            if (type == '0' || type == '\u0000') {
              out.parentFile?.mkdirs()
              var remaining = size
              FileOutputStream(out).use { fos ->
                while (remaining > 0) {
                  val r = gzip.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                  if (r < 0) break
                  fos.write(buffer, 0, r)
                  remaining -= r
                }
              }
              skipPaddingOnly(gzip, size)
              extracted++
              if (extracted % 50 == 0) onExtracted(extracted)
              continue
            }
          }
        }
        skipPadded(gzip, size)
      }
    }
    onExtracted(extracted)
    return extracted
  }

  private fun ensureLinuxDirectories(rootfs: File) {
    listOf("bin", "etc", "tmp", "proc", "sys", "dev", "root", "home", "usr", "var").forEach {
      File(rootfs, it).mkdirs()
    }
    val resolv = File(rootfs, "etc/resolv.conf")
    if (!resolv.exists()) {
      resolv.writeText("nameserver 8.8.8.8\nnameserver 1.1.1.1\n")
    }
  }

  fun sha256(file: File): String {
    val md = MessageDigest.getInstance("SHA-256")
    val buf = ByteArray(16 * 1024)
    FileInputStream(file).use { fis ->
      var r = fis.read(buf)
      while (r > 0) {
        md.update(buf, 0, r)
        r = fis.read(buf)
      }
    }
    return md.digest().joinToString("") { "%02x".format(it) }
  }

  private fun readFully(s: InputStream, dst: ByteArray): Int {
    var total = 0
    while (total < dst.size) {
      val r = s.read(dst, total, dst.size - total)
      if (r < 0) break
      total += r
    }
    return total
  }

  private fun skipPaddingOnly(s: InputStream, size: Long) {
    val rem = size % 512L
    if (rem != 0L) s.skip(512L - rem)
  }

  private fun skipPadded(s: InputStream, size: Long) {
    var left = size + if (size % 512L != 0L) 512L - (size % 512L) else 0L
    val buf = ByteArray(4096)
    while (left > 0) {
      val r = s.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
      if (r < 0) break
      left -= r
    }
  }

  private fun readString(bytes: ByteArray, offset: Int, len: Int): String {
    var end = offset
    while (end < offset + len && bytes[end].toInt() != 0) end++
    return String(bytes, offset, end - offset, StandardCharsets.UTF_8)
  }

  private fun parseOctal(bytes: ByteArray, offset: Int, len: Int): Long {
    var value = 0L
    for (i in offset until offset + len) {
      val b = bytes[i].toInt()
      if (b == 0 || b == ' '.code) {
        if (value == 0L) continue else break
      }
      if (b in '0'.code..'7'.code) value = (value shl 3) + (b - '0'.code)
    }
    return value
  }
}
