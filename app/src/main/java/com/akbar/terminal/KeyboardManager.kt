package com.akbar.terminal

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue

enum class TerminalExtraKey {
  ESC,
  CTRL,
  ALT,
  TAB,
  HOME,
  END,
  LEFT,
  UP,
  DOWN,
  RIGHT,
}

sealed interface KeyboardActionResult {
  data class UpdateInput(
    val value: TextFieldValue,
    val ctrlActive: Boolean = false,
    val altActive: Boolean = false,
    val feedback: String? = null,
  ) : KeyboardActionResult

  data object SubmitCommand : KeyboardActionResult
  data object ClearScreen : KeyboardActionResult
  data object CancelInputAndInterrupt : KeyboardActionResult
  data class SendRawByte(val byte: Byte, val feedback: String) : KeyboardActionResult
  data class NavigateHistory(val up: Boolean) : KeyboardActionResult
}

class KeyboardManager {
  private var lastSubmitMs = 0L

  fun canSubmitNow(debounceMs: Long = 90L): Boolean {
    val now = System.currentTimeMillis()
    if (now - lastSubmitMs < debounceMs) return false
    lastSubmitMs = now
    return true
  }

  fun handleExtraKey(
    key: TerminalExtraKey,
    currentValue: TextFieldValue,
    ctrlActive: Boolean,
    altActive: Boolean,
  ): KeyboardActionResult {
    return when (key) {
      TerminalExtraKey.ESC ->
        KeyboardActionResult.UpdateInput(
          value = currentValue,
          ctrlActive = false,
          altActive = false,
          feedback = "ESC aktif • modifier direset",
        )
      TerminalExtraKey.CTRL ->
        KeyboardActionResult.UpdateInput(
          value = currentValue,
          ctrlActive = !ctrlActive,
          altActive = false,
          feedback = if (!ctrlActive) "CTRL aktif" else null,
        )
      TerminalExtraKey.ALT ->
        KeyboardActionResult.UpdateInput(
          value = currentValue,
          ctrlActive = false,
          altActive = !altActive,
          feedback = if (!altActive) "ALT aktif" else null,
        )
      TerminalExtraKey.TAB -> {
        val start = currentValue.selection.min.coerceIn(0, currentValue.text.length)
        val end = currentValue.selection.max.coerceIn(0, currentValue.text.length)
        val nextText = currentValue.text.replaceRange(start, end, "  ")
        KeyboardActionResult.UpdateInput(
          value = TextFieldValue(nextText, TextRange(start + 2)),
          feedback = "TAB: spasi disisipkan",
        )
      }
      TerminalExtraKey.HOME ->
        KeyboardActionResult.UpdateInput(
          value = currentValue.copy(selection = TextRange(0)),
          feedback = "HOME",
        )
      TerminalExtraKey.END ->
        KeyboardActionResult.UpdateInput(
          value = currentValue.copy(selection = TextRange(currentValue.text.length)),
          feedback = "END",
        )
      TerminalExtraKey.LEFT ->
        KeyboardActionResult.UpdateInput(
          value = currentValue.copy(selection = TextRange((currentValue.selection.start - 1).coerceAtLeast(0))),
        )
      TerminalExtraKey.RIGHT ->
        KeyboardActionResult.UpdateInput(
          value = currentValue.copy(selection = TextRange((currentValue.selection.end + 1).coerceAtMost(currentValue.text.length))),
        )
      TerminalExtraKey.UP -> KeyboardActionResult.NavigateHistory(up = true)
      TerminalExtraKey.DOWN -> KeyboardActionResult.NavigateHistory(up = false)
    }
  }

  fun handleTextChange(
    oldValue: TextFieldValue,
    newValue: TextFieldValue,
    ctrlActive: Boolean,
    altActive: Boolean,
  ): KeyboardActionResult {
    val oldText = oldValue.text
    val newText = newValue.text

    if ((ctrlActive || altActive) && newText.length == oldText.length + 1) {
      val pos = (newValue.selection.start - 1).coerceIn(0, newText.lastIndex)
      val ch = newText[pos].uppercaseChar()
      if (ctrlActive) {
        return when (ch) {
          'L' -> KeyboardActionResult.ClearScreen
          'C' -> KeyboardActionResult.CancelInputAndInterrupt
          'D' -> KeyboardActionResult.SendRawByte(0x04, "CTRL+D (EOF)")
          'A' -> KeyboardActionResult.UpdateInput(oldValue.copy(selection = TextRange(0)), feedback = "CTRL+A")
          'E' -> KeyboardActionResult.UpdateInput(oldValue.copy(selection = TextRange(oldText.length)), feedback = "CTRL+E")
          'U' -> {
            val cursor = oldValue.selection.start.coerceIn(0, oldText.length)
            KeyboardActionResult.UpdateInput(TextFieldValue(oldText.substring(cursor), TextRange(0)), feedback = "CTRL+U")
          }
          'K' -> {
            val cursor = oldValue.selection.start.coerceIn(0, oldText.length)
            val kept = oldText.substring(0, cursor)
            KeyboardActionResult.UpdateInput(TextFieldValue(kept, TextRange(kept.length)), feedback = "CTRL+K")
          }
          else -> {
            val code = (ch.code - '@'.code)
            if (code in 1..26) KeyboardActionResult.SendRawByte(code.toByte(), "CTRL+$ch")
            else KeyboardActionResult.UpdateInput(oldValue, feedback = "CTRL+$ch")
          }
        }
      }
      return KeyboardActionResult.SendRawByte(0x1B, "ALT+$ch")
    }

    if (newText.length == oldText.length + 1 && newText.contains('\n')) {
      return KeyboardActionResult.SubmitCommand
    }

    return KeyboardActionResult.UpdateInput(newValue, ctrlActive = false, altActive = false)
  }
}
