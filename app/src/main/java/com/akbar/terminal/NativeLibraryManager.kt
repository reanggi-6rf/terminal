package com.akbar.terminal

import android.content.Context
import android.os.Build
import java.io.File
import java.io.FileInputStream
import java.util.concurrent.TimeUnit

enum class NativeCheckStatus(val label: String) {
  READY("READY"),
  NOT_INSTALLED("NOT INSTALLED"),
  NOT_SUPPORTED("NOT SUPPORTED"),
  ERROR("ERROR"),
}

data class NativeBinaryReport(
  val name: String,
  val fileName: String,
  val file: File?,
  val exists: Boolean,
  val executable: Boolean,
  val isArm64Elf: Boolean,
  val elfMachineLabel: String,
  val status: NativeCheckStatus,
  val detail: String,
)

data class NativeStackSnapshot(
  val nativeLibraryDir: String?,
  val supportedAbis: List<String>,
  val isArm64Device: Boolean,
  val jniStatus: NativeCheckStatus,
  val jniDetail: String,
  val nativePtyStatus: NativeCheckStatus,
  val nativePtyDetail: String,
  val prootBinaryReport: NativeBinaryReport,
  val prootLoaderReport: NativeBinaryReport,
  val tallocReport: NativeBinaryReport,
  val prootVersionStatus: NativeCheckStatus,
  val prootVersionOutput: String?,
  val prootVersionDetail: String,
  val arm64Status: NativeCheckStatus,
  val arm64Detail: String,
)

/**
 * Inspects native ARM64 libraries strictly inside `applicationInfo.nativeLibraryDir`
 * to comply with Android 10+ (API 29) SELinux W^X restrictions.
 */
class NativeLibraryManager(
  private val nativeLibDirProvider: () -> File?,
  private val supportedAbisProvider: () -> List<String> = { Build.SUPPORTED_ABIS.toList() },
) {
  constructor(context: Context) : this(
    nativeLibDirProvider = { context.applicationInfo?.nativeLibraryDir?.let { File(it) } },
    supportedAbisProvider = { Build.SUPPORTED_ABIS.toList() },
  )

  fun inspectStack(): NativeStackSnapshot {
    val nativeDir = nativeLibDirProvider()
    val abis = supportedAbisProvider()
    val isArm64 = abis.any { it.equals("arm64-v8a", ignoreCase = true) }

    val ptySoReport = inspectBinary(nativeDir, "Native PTY", "libakbar_pty.so")
    val prootReport = inspectBinary(nativeDir, "PRoot", "libproot.so")
    val loaderReport = inspectBinary(nativeDir, "PRoot Loader", "libproot-loader.so")
    val tallocReport = inspectBinary(nativeDir, "libtalloc", "libtalloc.so")

    val jniLoaded = NativePtyBridge.isLoaded
    val (jniStatus, jniDetail) =
      when {
        jniLoaded -> NativeCheckStatus.READY to "JNI libakbar_pty.so aktif."
        ptySoReport.exists && !jniLoaded ->
          NativeCheckStatus.ERROR to "libakbar_pty.so gagal dimuat: ${NativePtyBridge.loadError ?: "unknown"}"
        else ->
          NativeCheckStatus.NOT_INSTALLED to
            "libakbar_pty.so belum dibundel (-PenableNativePty=true butuh NDK + CMake)."
      }

    val (nativePtyStatus, nativePtyDetail) =
      when {
        jniLoaded -> NativeCheckStatus.READY to "openpty()/forkpty() native siap."
        ptySoReport.exists -> NativeCheckStatus.ERROR to "libakbar_pty.so ada namun gagal diinisialisasi."
        else -> NativeCheckStatus.NOT_INSTALLED to "Native PTY belum dikompilasi (NDK belum tersedia)."
      }

    val (prootVerStatus, prootVerOutput, prootVerDetail) = queryProotVersion(prootReport)

    val (arm64Status, arm64Detail) =
      when {
        isArm64 && prootReport.exists && !prootReport.isArm64Elf ->
          NativeCheckStatus.ERROR to "ABI perangkat ARM64 namun libproot.so bertipe ${prootReport.elfMachineLabel}."
        isArm64 -> NativeCheckStatus.READY to "ABI arm64-v8a didukung (${abis.joinToString(", ")})."
        else -> NativeCheckStatus.NOT_SUPPORTED to "ABI perangkat (${abis.joinToString(", ")}) bukan arm64-v8a."
      }

    return NativeStackSnapshot(
      nativeLibraryDir = nativeDir?.absolutePath,
      supportedAbis = abis,
      isArm64Device = isArm64,
      jniStatus = jniStatus,
      jniDetail = jniDetail,
      nativePtyStatus = nativePtyStatus,
      nativePtyDetail = nativePtyDetail,
      prootBinaryReport = prootReport,
      prootLoaderReport = loaderReport,
      tallocReport = tallocReport,
      prootVersionStatus = prootVerStatus,
      prootVersionOutput = prootVerOutput,
      prootVersionDetail = prootVerDetail,
      arm64Status = arm64Status,
      arm64Detail = arm64Detail,
    )
  }

  fun findProotBinary(): File? {
    val dir = nativeLibDirProvider() ?: return null
    return listOf("libproot.so", "proot").map { File(dir, it) }.firstOrNull { it.exists() && it.canExecute() }
  }

  fun buildDebianStartCommand(
    rootfsDir: File,
    tempDir: File,
    command: List<String> = emptyList(),
    userHome: String = "/root",
    workDir: String = "/root",
    term: String = "xterm-256color",
    envOverrides: Map<String, String> = emptyMap(),
  ): List<String>? {
    val prootFile = findProotBinary() ?: return null
    if (!rootfsDir.exists()) return null
    if (!tempDir.exists()) tempDir.mkdirs()
        ensureRootfsReady(rootfsDir)

    val shellInside =
      when {
        File(rootfsDir, "bin/bash").exists() -> "/bin/bash"
        File(rootfsDir, "usr/bin/bash").exists() -> "/usr/bin/bash"
        else -> "/bin/sh"
      }

    val envList = buildList {
      add("HOME=$userHome")
      add("TMPDIR=/tmp")
      add("TERM=$term")
      add("LANG=C.UTF-8")
      add("PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin")
      envOverrides.forEach { (k, v) -> if (k.isNotBlank()) add("$k=$v") }
    }

    val targetCmd = if (command.isNotEmpty()) command else listOf(shellInside, "-l")
    return buildList {
      add("PROOT_TMP_DIR=${tempDir.absolutePath}")
      add("PROOT_LOADER=${prootFile.parent}/libproot-loader.so")
      add("LD_LIBRARY_PATH=${prootFile.parent}")
      add(prootFile.absolutePath)
            add("LD_LIBRARY_PATH=${buildProotEnv(tempDir)["LD_LIBRARY_PATH"] ?: prootFile.parent}")
      add("-0")
      add("-r")
      add(rootfsDir.absolutePath)
      add("-b")
      add("/dev")
      add("-b")
      add("/proc")
      add("-b")
      add("/sys")
      add("-b")
      add("${tempDir.absolutePath}:/tmp")
      add("-w")
      add(workDir)
      add("/usr/bin/env")
      add("-i")
      addAll(envList)
      addAll(targetCmd)
    }
  }

  fun buildProotEnv(tempDir: File): Map<String, String> {
    val env = mutableMapOf("PROOT_TMP_DIR" to tempDir.absolutePath)
    val loader = nativeLibDirProvider()?.let { File(it, "libproot-loader.so") }
    if (loader != null && loader.exists() && loader.canExecute()) {
      env["PROOT_LOADER"] = loader.absolutePath
            env["LD_LIBRARY_PATH"] = loader.parentFile?.absolutePath ?: ""
      val libDir = File(tempDir.parentFile ?: tempDir, "proot-lib").apply { mkdirs() }; listOf("libtalloc.so" to "libtalloc.so.2", "libandroidshmem.so" to "libandroid-shmem.so").forEach { (s, n) -> runCatching { Runtime.getRuntime().exec(arrayOf("ln", "-sf", File(loader.parentFile, s).absolutePath, File(libDir, n).absolutePath)).waitFor() } }; env["LD_LIBRARY_PATH"] = libDir.absolutePath + ":" + (loader.parentFile?.absolutePath ?: "")
    }
    return env
  }

  private fun inspectBinary(nativeDir: File?, displayName: String, fileName: String): NativeBinaryReport {
    val file = nativeDir?.let { File(it, fileName) }
    if (file == null || !file.exists()) {
      return NativeBinaryReport(
        name = displayName,
        fileName = fileName,
        file = file,
        exists = false,
        executable = false,
        isArm64Elf = false,
        elfMachineLabel = "tidak ada",
        status = NativeCheckStatus.NOT_INSTALLED,
        detail = "$fileName belum dibundel di nativeLibraryDir.",
      )
    }
    val exec = file.canExecute()
    val elfInfo = readElfMachine(file)
    val status =
      when {
        !exec -> NativeCheckStatus.ERROR
        elfInfo.first !in setOf(ELF_MACHINE_AARCH64, ELF_MACHINE_ARM, ELF_MACHINE_X86_64) -> NativeCheckStatus.ERROR
        else -> NativeCheckStatus.READY
      }
    return NativeBinaryReport(
      name = displayName,
      fileName = fileName,
      file = file,
      exists = true,
      executable = exec,
      isArm64Elf = elfInfo.first == ELF_MACHINE_AARCH64,
      elfMachineLabel = elfInfo.second,
      status = status,
      detail = "${file.absolutePath} (${elfInfo.second})",
    )
  }

  private fun queryProotVersion(prootReport: NativeBinaryReport): Triple<NativeCheckStatus, String?, String> {
    val bin = prootReport.file
    if (!prootReport.exists || bin == null) {
      return Triple(
        NativeCheckStatus.NOT_INSTALLED,
        null,
        "PRoot belum terpasang. Sumber resmi: termux/proot >= 5.1.107.92 (GPL-3.0-or-later).",
      )
    }
    if (!prootReport.executable) {
      return Triple(NativeCheckStatus.ERROR, null, "libproot.so tidak dapat dieksekusi.")
    }
    return try {
      val proc = ProcessBuilder(bin.absolutePath, "--version").redirectErrorStream(true).start()
      if (!proc.waitFor(2, TimeUnit.SECONDS)) {
        proc.destroyForcibly()
        return Triple(NativeCheckStatus.ERROR, null, "Timeout menjalankan PRoot --version.")
      }
      val line = proc.inputStream.bufferedReader().readLines().firstOrNull { it.isNotBlank() }?.trim()?.take(120)
      if (proc.exitValue() == 0 && !line.isNullOrBlank()) {
        Triple(NativeCheckStatus.READY, line, "Versi: $line")
      } else {
        Triple(NativeCheckStatus.ERROR, line, "PRoot --version exit ${proc.exitValue()}")
      }
    } catch (e: Exception) {
      Triple(NativeCheckStatus.ERROR, null, "Gagal memeriksa versi: ${e.message}")
    }
  }

  private fun readElfMachine(file: File): Pair<Int, String> {
    return runCatching {
      val header = ByteArray(20)
      val read = FileInputStream(file).use { it.read(header) }
      if (read < 20 || header[0] != 0x7F.toByte() || header[1] != 'E'.code.toByte() ||
        header[2] != 'L'.code.toByte() || header[3] != 'F'.code.toByte()
      ) {
        return -1 to "bukan ELF"
      }
      val le = header[5].toInt() == 1
      val machine =
        if (le) ((header[19].toInt() and 0xFF) shl 8) or (header[18].toInt() and 0xFF)
        else ((header[18].toInt() and 0xFF) shl 8) or (header[19].toInt() and 0xFF)
      val label =
        when (machine) {
          ELF_MACHINE_AARCH64 -> "ARM64 (aarch64)"
          ELF_MACHINE_ARM -> "ARM32 (arm)"
          ELF_MACHINE_X86_64 -> "x86_64"
          else -> "ELF machine=$machine"
        }
      machine to label
    }.getOrDefault(-1 to "tidak terbaca")
  }

  companion object {
    const val REFERENCE_PROOT_VERSION = "5.1.107.92"
    const val REFERENCE_TALLOC_VERSION = "2.4.3+"
    const val REFERENCE_DEBIAN_VERSION = "12 (Bookworm) ARM64"
    private const val ELF_MACHINE_ARM = 40
    private const val ELF_MACHINE_X86_64 = 62
    private const val ELF_MACHINE_AARCH64 = 183
  }

    private fun ensureRootfsReady(rootfsDir: File) {
        runCatching {
            val resolv = File(File(rootfsDir, "etc").apply { mkdirs() }, "resolv.conf")
            if (resolv.absolutePath != resolv.canonicalPath || !resolv.exists() || resolv.length() == 0L) {
                resolv.delete()
                resolv.writeText("nameserver 8.8.8.8\nnameserver 1.1.1.1\n")
            }
        }
        for (dir in listOf("bin","sbin","usr/bin","usr/sbin","usr/local/bin","usr/local/sbin","usr/lib/apt/methods","usr/lib/dpkg")) {
            runCatching {
                File(rootfsDir, dir).listFiles()?.forEach { f ->
                    if (f.isFile && !f.canExecute()) f.setExecutable(true, false)
                }
            }
        }
    }
}
