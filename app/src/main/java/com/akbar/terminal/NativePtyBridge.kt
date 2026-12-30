package com.akbar.terminal

/**
 * JNI bridge for the real POSIX/Android NDK pseudo-terminal library (`libakbar_pty.so`).
 * Reports [isLoaded] = false honestly when `libakbar_pty.so` has not been compiled/bundled.
 */
object NativePtyBridge {
  const val LIBRARY_NAME = "akbar_pty"
  const val EXIT_CODE_RUNNING = -1000
  const val EXIT_CODE_INVALID = -1001

  @Volatile
  var isLoaded: Boolean = false
    private set

  @Volatile
  var loadError: String? = null
    private set

  init {
    tryLoad()
  }

  @Synchronized
  fun tryLoad(): Boolean {
    if (isLoaded) return true
    return runCatching {
      System.loadLibrary(LIBRARY_NAME)
      isLoaded = true
      loadError = null
      true
    }.getOrElse { err ->
      isLoaded = false
      loadError = "${err.javaClass.simpleName}: ${err.message ?: "lib$LIBRARY_NAME.so belum dibundel"}"
      false
    }
  }

  external fun nativeCreateSession(
    cmd: String,
    args: Array<String>,
    cwd: String,
    envp: Array<String>,
    rows: Int,
    cols: Int,
  ): Int

  external fun nativeWrite(sessionId: Int, data: ByteArray, length: Int): Int

  external fun nativeRead(sessionId: Int, buffer: ByteArray, maxLength: Int): Int

  external fun nativeResize(sessionId: Int, rows: Int, cols: Int): Int

  external fun nativeClose(sessionId: Int)

  external fun nativeGetExitCode(sessionId: Int): Int

  fun createSessionSafe(
    cmd: String,
    args: Array<String>,
    cwd: String,
    envp: Array<String>,
    rows: Int = 24,
    cols: Int = 80,
  ): Int {
    if (!isLoaded) return -1
    return runCatching {
      nativeCreateSession(cmd, args, cwd, envp, rows.coerceAtLeast(1), cols.coerceAtLeast(1))
    }.getOrDefault(-1)
  }

  fun writeSafe(sessionId: Int, data: ByteArray, length: Int = data.size): Int {
    if (!isLoaded || sessionId < 0 || length <= 0) return -1
    return runCatching { nativeWrite(sessionId, data, length) }.getOrDefault(-1)
  }

  fun readSafe(sessionId: Int, buffer: ByteArray, maxLength: Int = buffer.size): Int {
    if (!isLoaded || sessionId < 0 || maxLength <= 0) return -1
    return runCatching { nativeRead(sessionId, buffer, maxLength) }.getOrDefault(-1)
  }

  fun resizeSafe(sessionId: Int, rows: Int, cols: Int): Boolean {
    if (!isLoaded || sessionId < 0 || rows <= 0 || cols <= 0) return false
    return runCatching { nativeResize(sessionId, rows, cols) == 0 }.getOrDefault(false)
  }

  fun closeSafe(sessionId: Int) {
    if (!isLoaded || sessionId < 0) return
    runCatching { nativeClose(sessionId) }
  }

  fun getExitCodeSafe(sessionId: Int): Int {
    if (!isLoaded || sessionId < 0) return EXIT_CODE_INVALID
    return runCatching { nativeGetExitCode(sessionId) }.getOrDefault(EXIT_CODE_INVALID)
  }
}
