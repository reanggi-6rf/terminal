package com.akbar.terminal

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.KeyboardReturn
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val BgDark = Color(0xFF060907)
private val SurfaceDark = Color(0xFF0C120E)
private val KeyDark = Color(0xFF18221B)
private val BorderDark = Color(0xFF243328)
private val GreenAccent = Color(0xFF00E676)
private val TextWhite = Color(0xFFE8F3EC)
private val TextMuted = Color(0xFF7B9082)
private val ErrorRed = Color(0xFFFF6E6E)
private val NoticeAmber = Color(0xFFFFB74D)

@Composable
fun TerminalView(
  session: TerminalSession,
  modifier: Modifier = Modifier,
) {
  val uiState by session.state.collectAsState()
    val configuration = LocalConfiguration.current
    LaunchedEffect(configuration.screenWidthDp, configuration.screenHeightDp, uiState.backendMode) {
        val cols = ((configuration.screenWidthDp - 28) / 8.1).toInt().coerceIn(20, 200)
        val rows = ((configuration.screenHeightDp - 320) / 18).coerceIn(10, 100)
        session.resize(rows, cols)
    }
  val listState = rememberLazyListState()
  val focusRequester = remember { FocusRequester() }

  LaunchedEffect(uiState.scrollTick) {
    if (uiState.lines.isNotEmpty()) {
      listState.animateScrollToItem(uiState.lines.lastIndex)
    }
  }

  Column(
    modifier =
      modifier
        .fillMaxSize()
        .background(BgDark)
        .statusBarsPadding()
        .navigationBarsPadding()
        .imePadding(),
  ) {
    // Top Bar
    Row(
      modifier = Modifier.fillMaxWidth().background(SurfaceDark).padding(horizontal = 12.dp, vertical = 6.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = "VT64RM",
          color = GreenAccent,
          fontFamily = FontFamily.Monospace,
          fontWeight = FontWeight.Bold,
          fontSize = 15.sp,
        )
        Text(
          text =
            if (uiState.isRunning) {
              val modeTag =
                when (uiState.backendMode) {
                  ShellBackendMode.NATIVE_PTY -> "NATIVE PTY"
                  ShellBackendMode.PTY_PYTHON, ShellBackendMode.PTY_SCRIPT -> "PTY"
                  ShellBackendMode.PROCESS_PIPES -> "PIPES NON-PTY"
                }
              "$modeTag • ${uiState.currentDir}"
            } else {
              "BERHENTI • ${uiState.currentDir}"
            },
          color = TextMuted,
          fontFamily = FontFamily.Monospace,
          fontSize = 11.sp,
        )
      }
      IconButton(onClick = { if (uiState.isRunning) session.stopProcess() else session.restart() }) {
        Icon(
          imageVector = if (uiState.isRunning) Icons.Rounded.Stop else Icons.Rounded.Refresh,
          contentDescription = if (uiState.isRunning) "Hentikan proses" else "Mulai ulang shell",
          tint = if (uiState.isRunning) ErrorRed else GreenAccent,
        )
      }
      IconButton(onClick = session::clearScreen) {
        Icon(
          imageVector = Icons.Rounded.CleaningServices,
          contentDescription = "Bersihkan layar",
          tint = TextWhite,
        )
      }
    }
    HorizontalDivider(color = BorderDark)

    // Scrollable Output Buffer
    LazyColumn(
      state = listState,
      modifier = Modifier.weight(1f).fillMaxWidth(),
      contentPadding = PaddingValues(12.dp),
      verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
      items(items = uiState.lines, key = { it.id }) { line ->
        when (line.kind) {
          LineKind.BANNER ->
            Text(
              text = line.text,
              color = GreenAccent,
              fontFamily = FontFamily.Monospace,
              fontWeight = FontWeight.Bold,
              fontSize = 13.sp,
            )
          LineKind.COMMAND ->
            Text(
              text = "${line.promptLabel} ${line.text}",
              color = GreenAccent,
              fontFamily = FontFamily.Monospace,
              fontSize = 13.5.sp,
            )
          LineKind.STDOUT ->
            Text(
              text = line.text.trimEnd('\n'),
              color = TextWhite,
              fontFamily = FontFamily.Monospace,
              fontSize = 13.5.sp,
            )
          LineKind.STDERR ->
            Text(
              text = line.text.trimEnd('\n'),
              color = ErrorRed,
              fontFamily = FontFamily.Monospace,
              fontSize = 13.5.sp,
            )
          LineKind.CANCELLED ->
            Text(
              text = "${line.promptLabel} ${line.text}",
              color = ErrorRed,
              fontFamily = FontFamily.Monospace,
              fontSize = 13.5.sp,
            )
          LineKind.NOTICE ->
            Text(
              text = "• ${line.text}",
              color = NoticeAmber,
              fontFamily = FontFamily.Monospace,
              fontSize = 12.sp,
            )
        }
      }
    }

    uiState.feedback?.let { msg ->
      Text(
        text = msg,
        color = GreenAccent,
        fontFamily = FontFamily.Monospace,
        fontSize = 10.sp,
        modifier = Modifier.fillMaxWidth().background(SurfaceDark).padding(horizontal = 12.dp, vertical = 2.dp),
      )
    }

    // Input Bar + Enter Button
    HorizontalDivider(color = BorderDark)
    Row(
      modifier = Modifier.fillMaxWidth().background(SurfaceDark).padding(horizontal = 10.dp, vertical = 6.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = uiState.prompt,
          color = GreenAccent,
          fontFamily = FontFamily.Monospace,
          fontSize = 10.sp,
        )
        BasicTextField(
          value = uiState.input,
          onValueChange = session::onInputChange,
          singleLine = true,
          cursorBrush = SolidColor(GreenAccent),
          textStyle = TextStyle(color = TextWhite, fontFamily = FontFamily.Monospace, fontSize = 14.sp),
          keyboardOptions =
            KeyboardOptions(
              capitalization = KeyboardCapitalization.None,
              autoCorrectEnabled = false,
              keyboardType = KeyboardType.Ascii,
              imeAction = ImeAction.Send,
            ),
          keyboardActions = KeyboardActions(onSend = { session.submitCommand() }, onDone = { session.submitCommand() }),
          modifier = Modifier.fillMaxWidth().heightIn(min = 32.dp).focusRequester(focusRequester),
        )
      }
      Spacer(Modifier.width(8.dp))
      Surface(
        shape = RoundedCornerShape(8.dp),
        color = GreenAccent,
        modifier = Modifier.heightIn(min = 48.dp).clickable { session.submitCommand() },
      ) {
        Row(
          modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Icon(Icons.AutoMirrored.Rounded.KeyboardReturn, contentDescription = "Enter", tint = BgDark, modifier = Modifier.size(18.dp))
          Spacer(Modifier.width(4.dp))
          Text("ENTER", color = BgDark, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 12.sp)
        }
      }
    }

    // Extra Keys Row 1
    Row(
      modifier = Modifier.fillMaxWidth().background(BgDark).padding(horizontal = 4.dp, vertical = 4.dp),
      horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
      ExtraKey("ESC", false, { session.onExtraKey(TerminalExtraKey.ESC); focusRequester.requestFocus() }, Modifier.weight(1f))
      ExtraKey("CTRL", uiState.ctrlActive, { session.onExtraKey(TerminalExtraKey.CTRL); focusRequester.requestFocus() }, Modifier.weight(1f))
      ExtraKey("ALT", uiState.altActive, { session.onExtraKey(TerminalExtraKey.ALT); focusRequester.requestFocus() }, Modifier.weight(1f))
      ExtraKey("TAB", false, { session.onExtraKey(TerminalExtraKey.TAB); focusRequester.requestFocus() }, Modifier.weight(1f))
      ExtraKey("HOME", false, { session.onExtraKey(TerminalExtraKey.HOME); focusRequester.requestFocus() }, Modifier.weight(1f))
      ExtraKey("END", false, { session.onExtraKey(TerminalExtraKey.END); focusRequester.requestFocus() }, Modifier.weight(1f))
    }

    // Extra Keys Row 2 (Arrows)
    Row(
      modifier = Modifier.fillMaxWidth().background(BgDark).padding(start = 4.dp, end = 4.dp, bottom = 6.dp),
      horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
      ArrowKey(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, "Kiri", { session.onExtraKey(TerminalExtraKey.LEFT); focusRequester.requestFocus() }, Modifier.weight(1f))
      ArrowKey(Icons.Rounded.KeyboardArrowUp, "Atas", { session.onExtraKey(TerminalExtraKey.UP); focusRequester.requestFocus() }, Modifier.weight(1f))
      ArrowKey(Icons.Rounded.KeyboardArrowDown, "Bawah", { session.onExtraKey(TerminalExtraKey.DOWN); focusRequester.requestFocus() }, Modifier.weight(1f))
      ArrowKey(Icons.AutoMirrored.Rounded.KeyboardArrowRight, "Kanan", { session.onExtraKey(TerminalExtraKey.RIGHT); focusRequester.requestFocus() }, Modifier.weight(1f))
    }
  }
}

@Composable
private fun ExtraKey(label: String, active: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
  Surface(
    shape = RoundedCornerShape(6.dp),
    color = if (active) GreenAccent else KeyDark,
    border = BorderStroke(1.dp, if (active) GreenAccent else BorderDark),
    modifier = modifier.heightIn(min = 48.dp).clickable(onClick = onClick),
  ) {
    Box(contentAlignment = Alignment.Center) {
      Text(
        text = label,
        color = if (active) BgDark else TextWhite,
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Bold,
        fontSize = 11.sp,
      )
    }
  }
}

@Composable
private fun ArrowKey(
  icon: androidx.compose.ui.graphics.vector.ImageVector,
  desc: String,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Surface(
    shape = RoundedCornerShape(6.dp),
    color = KeyDark,
    border = BorderStroke(1.dp, BorderDark),
    modifier = modifier.heightIn(min = 48.dp).clickable(onClick = onClick),
  ) {
    Box(contentAlignment = Alignment.Center) {
      Icon(icon, contentDescription = desc, tint = GreenAccent, modifier = Modifier.size(20.dp))
    }
  }
}
