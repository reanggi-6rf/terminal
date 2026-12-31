package com.akbar.terminal

import androidx.compose.runtime.Immutable
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class LineKind {
  BANNER,
  COMMAND,
  STDOUT,
  STDERR,
  NOTICE,
  CANCELLED,
}

@Immutable
data class TerminalOutputLine(
  val id: Long,
  val kind: LineKind,
  val text: String,
  val promptLabel: String = "",
  val timestamp: String = "",
)

@Immutable
data class SessionUiState(
  val sessionId: String = "session-1",
  val user: String = "akbar",
  val host: String = "android",
  val currentDir: String = "~",
  val isRunning: Boolean = false,
  val backendMode: ShellBackendMode = ShellBackendMode.PROCESS_PIPES,
  val lines: List<TerminalOutputLine> = emptyList(),
  val history: List<String> = emptyList(),
  val input: TextFieldValue = TextFieldValue(""),
  val ctrlActive: Boolean = false,
  val altActive: Boolean = false,
  val feedback: String? = null,
  val scrollTick: Int = 0,
) {
  val prompt: String
    get() = "$user@$host:$currentDir$"
}

class TerminalSession(
    private val initialCommand: String? = null,
  private val homeDir: File,
  private val tempDir: File,
  private val sessionId: String = "session-1",
  private val keyboardManager: KeyboardManager = KeyboardManager(),
) {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
  private var nextLineId = 1L
  private var historyIndex: Int? = null
  private var draftText: String = ""

  private val _state =
    MutableStateFlow(
      SessionUiState(
        sessionId = sessionId,
        lines =
          listOf(
            TerminalOutputLine(
              id = nextLineId++,
              kind = LineKind.BANNER,
              text = "VT64RM • Shell lokal Android (non-root)",
              timestamp = now(),
            ),
          ),
      ),
    )
  val state: StateFlow<SessionUiState> = _state.asStateFlow()

  private val shell =
    ShellManager(
      homeDir = homeDir,
      tempDir = tempDir,
      sessionId = sessionId,
      onEvent = ::onShellEvent,
    )

  fun start() {
    scope.launch(Dispatchers.IO) { shell.start(homeDir)
        initialCommand?.let { cmd -> scope.launch { kotlinx.coroutines.delay(800); shell.sendCommand("mkdir -p ../linux/debian-arm64/rootfs/etc && printf 'nameserver 8.8.8.8\nnameserver 1.1.1.1\n' > ../linux/debian-arm64/rootfs/etc/resolv.conf; " + cmd) } } }
  }

  fun restart() {
    scope.launch(Dispatchers.IO) { shell.restart() }
  }

  fun stopProcess() {
    shell.stopProcess()
    _state.update { it.copy(feedback = "Menghentikan proses…") }
  }

  fun resize(rows: Int, cols: Int) {
    shell.resize(rows, cols)
  }

  fun clearScreen() {
    _state.update {
      it.copy(
        lines = listOf(TerminalOutputLine(nextLineId++, LineKind.NOTICE, "Layar dibersihkan.", timestamp = now())),
        ctrlActive = false,
        altActive = false,
        feedback = "Layar dibersihkan",
        scrollTick = it.scrollTick + 1,
      )
    }
  }

  fun onInputChange(newValue: TextFieldValue) {
    val current = _state.value
    when (val res = keyboardManager.handleTextChange(current.input, newValue, current.ctrlActive, current.altActive)) {
      is KeyboardActionResult.UpdateInput -> {
        if (res.value.text != current.input.text) historyIndex = null
        _state.update {
          it.copy(
            input = res.value,
            ctrlActive = res.ctrlActive,
            altActive = res.altActive,
            feedback = res.feedback,
          )
        }
      }
      KeyboardActionResult.SubmitCommand -> submitCommand()
      KeyboardActionResult.ClearScreen -> clearScreen()
      KeyboardActionResult.CancelInputAndInterrupt -> {
        val hadText = current.input.text.isNotEmpty()
        _state.update {
          it.copy(
            lines = append(it.lines, TerminalOutputLine(nextLineId++, LineKind.CANCELLED, "${current.input.text}^C", current.prompt, now())),
            input = TextFieldValue(""),
            ctrlActive = false,
            altActive = false,
            feedback = "CTRL+C",
            scrollTick = it.scrollTick + 1,
          )
        }
        if (!hadText && shell.isRunning) {
          scope.launch { shell.sendControlByte(0x03) }
        }
      }
      is KeyboardActionResult.SendRawByte -> {
        _state.update { it.copy(ctrlActive = false, altActive = false, feedback = res.feedback) }
        scope.launch { shell.sendControlByte(res.byte) }
      }
      is KeyboardActionResult.NavigateHistory -> navigateHistory(res.up)
    }
  }

  fun onExtraKey(key: TerminalExtraKey) {
    val current = _state.value
    when (val res = keyboardManager.handleExtraKey(key, current.input, current.ctrlActive, current.altActive)) {
      is KeyboardActionResult.UpdateInput ->
        _state.update {
          it.copy(
            input = res.value,
            ctrlActive = res.ctrlActive,
            altActive = res.altActive,
            feedback = res.feedback,
          )
        }
      is KeyboardActionResult.NavigateHistory -> navigateHistory(res.up)
      else -> Unit
    }
  }

  fun submitCommand() {
    if (!keyboardManager.canSubmitNow()) return
    val current = _state.value
    val cmd = current.input.text
    historyIndex = null
    draftText = ""

    _state.update {
      it.copy(
        lines = if (_state.value.backendMode == ShellBackendMode.NATIVE_PTY) it.lines else append(it.lines, TerminalOutputLine(nextLineId++, LineKind.COMMAND, cmd, current.prompt, now())),
        history = if (cmd.isNotBlank()) it.history + cmd else it.history,
        input = TextFieldValue(""),
        ctrlActive = false,
        altActive = false,
        scrollTick = it.scrollTick + 1,
      )
    }

    if (true) {
      scope.launch {
        if (shell.isRunning) {
          shell.sendCommand(cmd)
        } else {
          appendLine(LineKind.NOTICE, "Shell belum aktif. Tekan Restart untuk memulai.")
        }
      }
    }
  }

  private fun navigateHistory(up: Boolean) {
    val hist = _state.value.history
    if (hist.isEmpty()) return
    if (up) {
      val next = if (historyIndex == null) {
        draftText = _state.value.input.text
        hist.lastIndex
      } else (historyIndex!! - 1).coerceAtLeast(0)
      historyIndex = next
      val cmd = hist[next]
      _state.update { it.copy(input = TextFieldValue(cmd, TextRange(cmd.length)), feedback = "Riwayat ${next + 1}/${hist.size}") }
    } else {
      val idx = historyIndex ?: return
      if (idx >= hist.lastIndex) {
        historyIndex = null
        _state.update { it.copy(input = TextFieldValue(draftText, TextRange(draftText.length)), feedback = null) }
      } else {
        val next = idx + 1
        historyIndex = next
        val cmd = hist[next]
        _state.update { it.copy(input = TextFieldValue(cmd, TextRange(cmd.length)), feedback = "Riwayat ${next + 1}/${hist.size}") }
      }
    }
  }

  private fun onShellEvent(event: ShellStreamEvent) {
    when (event) {
      is ShellStreamEvent.Started -> {
        _state.update {
          it.copy(
            isRunning = true,
            backendMode = event.backendMode,
            currentDir = displayDir(event.workingDir),
            lines =
              append(
                it.lines,
                TerminalOutputLine(
                  nextLineId++,
                  LineKind.NOTICE,
                  "Aktif: ${event.shellPath} • ${event.backendMode.displayLabel}",
                  timestamp = now(),
                ),
              ),
            scrollTick = it.scrollTick + 1,
          )
        }
      }
      is ShellStreamEvent.Stdout -> appendLine(LineKind.STDOUT, event.text)
      is ShellStreamEvent.Stderr -> appendLine(LineKind.STDERR, event.text)
      is ShellStreamEvent.WorkingDirChanged -> _state.update { it.copy(currentDir = displayDir(event.path)) }
      is ShellStreamEvent.Exited -> {
        _state.update {
          it.copy(
            isRunning = false,
            lines =
              append(
                it.lines,
                TerminalOutputLine(
                  nextLineId++,
                  LineKind.NOTICE,
                  if (event.stoppedByUser) "Dihentikan (exit ${event.exitCode})." else "Shell berakhir (exit ${event.exitCode}).",
                  timestamp = now(),
                ),
              ),
            scrollTick = it.scrollTick + 1,
          )
        }
      }
      is ShellStreamEvent.Error -> appendLine(LineKind.STDERR, event.message)
    }
  }

  private fun appendLine(kind: LineKind, text: String) {
    if (text.isEmpty()) return
    _state.update { state ->
      val last = state.lines.lastOrNull()
      val updated =
        if (last != null && last.kind == kind && (kind == LineKind.STDOUT || kind == LineKind.STDERR) && last.text.length < 4000) {
          state.lines.dropLast(1) + last.copy(text = last.text + text)
        } else {
          append(state.lines, TerminalOutputLine(nextLineId++, kind, text, timestamp = now()))
        }
      state.copy(lines = updated, scrollTick = state.scrollTick + 1)
    }
  }

  private fun append(lines: List<TerminalOutputLine>, line: TerminalOutputLine, limit: Int = 500): List<TerminalOutputLine> {
    val next = lines + line
    return if (next.size > limit) next.takeLast(limit) else next
  }

  private fun displayDir(path: String): String {
    val home = homeDir.absolutePath
    return when {
      path == home -> "~"
      path.startsWith("$home/") -> "~${path.removePrefix(home)}"
      else -> path
    }
  }

  private fun now(): String = timeFormat.format(Date())

  fun close() {
    shell.close()
    scope.cancel()
  }
}
