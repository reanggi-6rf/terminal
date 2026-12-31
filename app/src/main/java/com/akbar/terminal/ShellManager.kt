package com.akbar.terminal

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.UUID

enum class ShellBackendMode(val displayLabel: String, val isTruePty: Boolean) {
  NATIVE_PTY("Native PTY (NDK/JNI)", true),
  PTY_PYTHON("PTY (Python Bridge)", true),
  PTY_SCRIPT("PTY (script utility)", true),
  PROCESS_PIPES("Pipes (ProcessBuilder non-PTY)", false),
}

sealed interface ShellStreamEvent {
  data class Started(val shellPath: String, val workingDir: String, val backendMode: ShellBackendMode) : ShellStreamEvent
  data class Stdout(val text: String) : ShellStreamEvent
  data class Stderr(val text: String) : ShellStreamEvent
  data class WorkingDirChanged(val path: String) : ShellStreamEvent
  data class Exited(val exitCode: Int, val stoppedByUser: Boolean) : ShellStreamEvent
  data class Error(val message: String) : ShellStreamEvent
}

/**
 * Real interactive non-root shell manager.
 * Uses NDK/JNI openpty()/forkpty() via [NativePtyBridge] first when bundled,
 * then falls back to OS PTY bridges (python3 pty / script), and finally
 * clearly labeled ProcessBuilder pipes when no PTY backend is available.
 */
class ShellManager(
  private val homeDir: File,
  private val tempDir: File,
  private val sessionId: String = "session-1",
  private val onEvent: (ShellStreamEvent) -> Unit,
) {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val markerToken = UUID.randomUUID().toString().replace("-", "").take(8)
  private val cwdMarker = "__AKBAR_CWD_${markerToken}__:"

  @Volatile
  private var process: Process? = null

  @Volatile
  private var nativeSessionId: Int = -1

  @Volatile
  private var stdin: BufferedOutputStream? = null

  @Volatile
  private var stoppedByUser = false

  @Volatile
  var currentRows: Int = 24
    private set

  @Volatile
  var currentCols: Int = 80
    private set

  @Volatile
  var currentWorkingDir: String = homeDir.absolutePath
    private set

  @Volatile
  var activeShellPath: String? = null
    private set

  @Volatile
  var backendMode: ShellBackendMode = ShellBackendMode.PROCESS_PIPES
    private set

  private var stdoutJob: Job? = null
  private var stderrJob: Job? = null
  private var waitJob: Job? = null

  val isRunning: Boolean
    get() =
      if (nativeSessionId >= 0) {
        NativePtyBridge.getExitCodeSafe(nativeSessionId) == NativePtyBridge.EXIT_CODE_RUNNING
      } else {
        process?.let { runCatching { it.isAlive }.getOrDefault(false) } ?: false
      }

  @Synchronized
  fun start(initialDir: File = homeDir, preferPty: Boolean = true): Boolean {
    if (isRunning) return true
    stoppedByUser = false

    if (!homeDir.exists()) homeDir.mkdirs()
    if (!tempDir.exists()) tempDir.mkdirs()
    val workDir = if (initialDir.exists() && initialDir.isDirectory) initialDir else homeDir

    val shellBinary = findAvailableShell()
    if (shellBinary == null) {
      onEvent(ShellStreamEvent.Error("Binary shell lokal tidak ditemukan di perangkat."))
      return false
    }

    if (preferPty && NativePtyBridge.isLoaded) {
      val env = arrayOf(
        "HOME=${homeDir.absolutePath}",
        "PWD=${workDir.absolutePath}",
        "TMPDIR=${tempDir.absolutePath}",
        "TERM=xterm-256color",
            "PS1=akbar@android:\\w \\$ ",
        "LANG=C.UTF-8",
        "AKBAR_TERMINAL=1",
        "AKBAR_SESSION_ID=$sessionId",
        "AKBAR_BACKEND=NATIVE_PTY",
      )
      val sid =
        NativePtyBridge.createSessionSafe(
          cmd = shellBinary,
          args = arrayOf("-i"),
          cwd = workDir.absolutePath,
          envp = env,
          rows = currentRows,
          cols = currentCols,
        )
      if (sid >= 0) {
        nativeSessionId = sid
        activeShellPath = shellBinary
        backendMode = ShellBackendMode.NATIVE_PTY
        currentWorkingDir = workDir.absolutePath
        onEvent(ShellStreamEvent.Started(shellBinary, workDir.absolutePath, backendMode))
        stdoutJob = scope.launch { readNativeLoop(sid) }
        waitJob = scope.launch {
          stdoutJob?.join()
          val code = NativePtyBridge.getExitCodeSafe(sid).let {
            if (it == NativePtyBridge.EXIT_CODE_RUNNING || it == NativePtyBridge.EXIT_CODE_INVALID) -1 else it
          }
          val userStopped = stoppedByUser
          NativePtyBridge.closeSafe(sid)
          if (nativeSessionId == sid) nativeSessionId = -1
          onEvent(ShellStreamEvent.Exited(code, userStopped))
        }
        return true
      }
    }

    val (commandList, mode) = resolveLaunchCommand(shellBinary, preferPty)

    return try {
      val builder = ProcessBuilder(commandList)
      builder.directory(workDir)
      builder.redirectErrorStream(false)
      val env = builder.environment()
      env["HOME"] = homeDir.absolutePath
      env["PWD"] = workDir.absolutePath
      env["TMPDIR"] = tempDir.absolutePath
      env["TERM"] = "xterm-256color"
      env["LANG"] = "en_US.UTF-8"
      env["COLUMNS"] = currentCols.toString()
      env["LINES"] = currentRows.toString()
      env["AKBAR_TERMINAL"] = "1"
      env["AKBAR_SESSION_ID"] = sessionId
      env["AKBAR_BACKEND"] = mode.name

      val proc = builder.start()
      process = proc
      activeShellPath = shellBinary
      backendMode = mode
      currentWorkingDir = workDir.absolutePath
      stdin = BufferedOutputStream(proc.outputStream)
      onEvent(ShellStreamEvent.Started(shellBinary, workDir.absolutePath, mode))

      stdoutJob = scope.launch { readStream(proc.inputStream, isError = false) }
      stderrJob = scope.launch { readStream(proc.errorStream, isError = true) }
      waitJob = scope.launch {
        val code = runCatching { proc.waitFor() }.getOrDefault(-1)
        stdoutJob?.join()
        stderrJob?.join()
        val userStopped = stoppedByUser
        closeStreams()
        process = null
        onEvent(ShellStreamEvent.Exited(code, userStopped))
      }
      true
    } catch (e: Exception) {
      onEvent(ShellStreamEvent.Error("Gagal menjalankan shell ($mode): ${e.message ?: e.javaClass.simpleName}"))
      false
    }
  }

  private fun readNativeLoop(sessionId: Int) {
    val buffer = ByteArray(4096)
    val pending = StringBuilder()
    try {
      while (scope.isActive) {
        val read = NativePtyBridge.readSafe(sessionId, buffer, buffer.size)
        if (read <= 0) break
        val text = stripAnsi(String(buffer, 0, read, StandardCharsets.UTF_8))
        handleStdoutChunk(text, pending)
      }
      if (pending.isNotEmpty()) emitStdoutLine(pending.toString(), addNewline = false)
    } catch (_: Exception) {
      // Closed on session teardown
    }
  }

  private fun resolveLaunchCommand(shellBinary: String, preferPty: Boolean): Pair<List<String>, ShellBackendMode> {
    if (preferPty) {
      val python3 = findExecutable("python3")
      if (python3 != null && supportsPythonPty(python3)) {
        return listOf(python3, "-u", "-c", "import pty, os; pty.spawn([\"$shellBinary\", \"-i\"])") to
          ShellBackendMode.PTY_PYTHON
      }
      val scriptBin = findExecutable("script")
      if (scriptBin != null) {
        return listOf(scriptBin, "-qfc", shellBinary, "/dev/null") to ShellBackendMode.PTY_SCRIPT
      }
    }
    return listOf(shellBinary) to ShellBackendMode.PROCESS_PIPES
  }

  private fun supportsPythonPty(pythonPath: String): Boolean {
    return runCatching {
      val proc = ProcessBuilder(pythonPath, "-c", "import pty; print('OK')").redirectErrorStream(true).start()
      val out = proc.inputStream.bufferedReader().readText()
      proc.waitFor() == 0 && out.contains("OK")
    }.getOrDefault(false)
  }

  private fun readStream(stream: InputStream, isError: Boolean) {
    val buffer = ByteArray(4096)
    val pending = StringBuilder()
    try {
      while (scope.isActive) {
        val read = stream.read(buffer)
        if (read <= 0) break
        val text = stripAnsi(String(buffer, 0, read, StandardCharsets.UTF_8))
        if (isError) {
          if (text.isNotEmpty()) onEvent(ShellStreamEvent.Stderr(text))
          continue
        }
        handleStdoutChunk(text, pending)
      }
      if (!isError && pending.isNotEmpty()) {
        emitStdoutLine(pending.toString(), addNewline = false)
      }
    } catch (_: Exception) {
      // Closed when process terminates
    }
  }

  private fun handleStdoutChunk(text: String, pending: StringBuilder) {
    if (text.contains(cwdMarker) || pending.isNotEmpty()) {
      pending.append(text)
      var nl = pending.indexOf('\n')
      while (nl >= 0) {
        emitStdoutLine(pending.substring(0, nl), addNewline = true)
        pending.delete(0, nl + 1)
        nl = pending.indexOf('\n')
      }
      if (pending.isNotEmpty() && !cwdMarker.startsWith(pending.toString()) && !pending.contains(cwdMarker)) {
        onEvent(ShellStreamEvent.Stdout(pending.toString()))
        pending.setLength(0)
      }
    } else if (text.isNotEmpty()) {
      onEvent(ShellStreamEvent.Stdout(text))
    }
  }

  private fun emitStdoutLine(line: String, addNewline: Boolean) {
    val idx = line.indexOf(cwdMarker)
    if (idx >= 0) {
      val before = line.substring(0, idx)
      if (before.isNotEmpty()) onEvent(ShellStreamEvent.Stdout(before + if (addNewline) "\n" else ""))
      val resolved = line.substring(idx + cwdMarker.length).trim()
      if (resolved.isNotEmpty()) {
        currentWorkingDir = resolved
        onEvent(ShellStreamEvent.WorkingDirChanged(resolved))
      }
    } else {
      onEvent(ShellStreamEvent.Stdout(line + if (addNewline) "\n" else ""))
    }
  }

  fun resize(rows: Int, cols: Int): Boolean {
    currentRows = rows.coerceIn(1, 500)
    currentCols = cols.coerceIn(1, 500)
    val sid = nativeSessionId
    return if (sid >= 0) NativePtyBridge.resizeSafe(sid, currentRows, currentCols) else false
  }

  suspend fun sendCommand(command: String): Boolean = withContext(Dispatchers.IO) {
    val payload =
      if (CD_PATTERN.containsMatchIn(command.trim())) {
        "$command\nprintf '\\n$cwdMarker%s\\n' \"\$PWD\"\n"
      } else {
        "$command\n"
      }
    val bytes = payload.toByteArray(StandardCharsets.UTF_8)
    val sid = nativeSessionId
    if (sid >= 0) {
      return@withContext NativePtyBridge.writeSafe(sid, bytes, bytes.size) > 0
    }
    val out = stdin
    if (!isRunning || out == null) {
      onEvent(ShellStreamEvent.Error("Shell belum aktif."))
      return@withContext false
    }
    try {
      out.write(bytes)
      out.flush()
      true
    } catch (e: Exception) {
      onEvent(ShellStreamEvent.Error("Gagal mengirim perintah: ${e.message}"))
      false
    }
  }


    private fun shellPid(): Int {
        val proc = process ?: return -1
        return runCatching {
            val f = proc.javaClass.getDeclaredField("pid")
            f.isAccessible = true
            f.getInt(proc)
        }.getOrDefault(-1)
    }

    private fun interruptChildProcesses() {
        val root = shellPid()
        if (root <= 0) return
        val parents = mutableMapOf<Int, Int>()
        java.io.File("/proc").listFiles()?.forEach { dir ->
            val pid = dir.name.toIntOrNull() ?: return@forEach
            runCatching {
                val stat = java.io.File(dir, "stat").readText()
                val rest = stat.substring(stat.lastIndexOf(')') + 2).split(" ")
                parents[pid] = rest[1].toInt()
            }
        }
        val targets = mutableListOf<Int>()
        var frontier = listOf(root)
        while (frontier.isNotEmpty()) {
            val next = parents.filterValues { it in frontier }.keys.toList()
            targets.addAll(next)
            frontier = next
        }
        targets.forEach { pid ->
            runCatching { android.os.Process.sendSignal(pid, 2) }
        }
    }

  suspend fun sendControlByte(value: Byte): Boolean = withContext(Dispatchers.IO) {
        if (value.toInt() == 0x03 && nativeSessionId < 0) interruptChildProcesses()
    val sid = nativeSessionId
    if (sid >= 0) {
      return@withContext NativePtyBridge.writeSafe(sid, byteArrayOf(value), 1) > 0
    }
    val out = stdin ?: return@withContext false
    if (!isRunning) return@withContext false
    runCatching {
      out.write(byteArrayOf(value))
      out.flush()
      true
    }.getOrDefault(false)
  }

  fun stopProcess() {
    val sid = nativeSessionId
    if (sid >= 0) {
      stoppedByUser = true
      scope.launch {
        NativePtyBridge.writeSafe(sid, byteArrayOf(0x03), 1)
        Thread.sleep(100)
        NativePtyBridge.closeSafe(sid)
        if (nativeSessionId == sid) nativeSessionId = -1
      }
      return
    }
    val proc = process ?: return
    stoppedByUser = true
    scope.launch {
      runCatching {
        stdin?.write(byteArrayOf(0x03))
        stdin?.flush()
      }
      runCatching { proc.destroy() }
      Thread.sleep(150)
      if (runCatching { proc.isAlive }.getOrDefault(false)) {
        runCatching { proc.destroyForcibly() }
      }
    }
  }

  fun restart(dir: File = File(currentWorkingDir), preferPty: Boolean = true): Boolean {
    terminateSync()
    return start(dir, preferPty)
  }

  private fun terminateSync() {
    stoppedByUser = true
    val sid = nativeSessionId
    if (sid >= 0) {
      NativePtyBridge.closeSafe(sid)
      nativeSessionId = -1
    }
    process?.let { proc ->
      runCatching { proc.destroy() }
      if (runCatching { proc.isAlive }.getOrDefault(false)) {
        runCatching { proc.destroyForcibly() }
      }
    }
    closeStreams()
    process = null
  }

  private fun closeStreams() {
    runCatching { stdin?.close() }
    stdin = null
  }

  fun close() {
    terminateSync()
    scope.cancel()
  }

  companion object {
    private val CANDIDATE_SHELLS = listOf("/system/bin/sh", "/system/bin/mksh", "/bin/sh", "/usr/bin/sh")
    private val CD_PATTERN = Regex("""(?:^|&&|\|\||;)\s*cd(?:\s|$)""")
    private val ANSI_PATTERN = Regex("""\u001B\[[0-9;?]*[ -/]*[@-~]|\u001B\][^\u0007\u001B]*(?:\u0007|\u001B\\)""")

    fun findAvailableShell(): String? =
      CANDIDATE_SHELLS.firstOrNull { File(it).let { f -> f.exists() && f.canExecute() } }

    fun findExecutable(name: String): String? {
      val pathDirs = (System.getenv("PATH") ?: "/system/bin:/system/xbin:/usr/local/bin:/usr/bin:/bin")
        .split(":")
        .filter { it.isNotBlank() }
      for (dir in pathDirs) {
        val f = File(dir, name)
        if (f.exists() && f.canExecute()) return f.absolutePath
      }
      return null
    }

    fun stripAnsi(input: String): String =
      input.replace("\r\n", "\n").replace("\r", "").replace(ANSI_PATTERN, "")
  }
}
