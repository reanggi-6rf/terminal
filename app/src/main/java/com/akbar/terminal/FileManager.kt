package com.akbar.terminal

import java.io.File

data class FileItem(
  val name: String,
  val path: String,
  val isDirectory: Boolean,
  val sizeBytes: Long,
  val canRead: Boolean,
  val canWrite: Boolean,
)

class FileManager(val rootDir: File) {

  init {
    if (!rootDir.exists()) rootDir.mkdirs()
  }

  private fun resolveInsideRoot(target: File): File {
    val canonicalRoot = rootDir.canonicalFile
    val canonicalTarget = target.canonicalFile
    if (canonicalTarget.path != canonicalRoot.path &&
      !canonicalTarget.path.startsWith(canonicalRoot.path + File.separator)
    ) {
      throw SecurityException("Akses ditolak: jalur berada di luar direktori privat aplikasi.")
    }
    return canonicalTarget
  }

  fun list(dir: File = rootDir): Result<List<FileItem>> = runCatching {
    val safe = resolveInsideRoot(dir)
    require(safe.exists() && safe.isDirectory) { "Direktori tidak ditemukan: ${safe.name}" }
    safe.listFiles()
      .orEmpty()
      .map { f ->
        FileItem(
          name = f.name,
          path = f.absolutePath,
          isDirectory = f.isDirectory,
          sizeBytes = if (f.isFile) f.length() else 0L,
          canRead = f.canRead(),
          canWrite = f.canWrite(),
        )
      }
      .sortedWith(compareByDescending<FileItem> { it.isDirectory }.thenBy { it.name.lowercase() })
  }

  fun createDirectory(parent: File, name: String): Result<File> = runCatching {
    val clean = validateName(name)
    val target = resolveInsideRoot(File(parent, clean))
    check(!target.exists()) { "Folder '$clean' sudah ada." }
    check(target.mkdirs()) { "Gagal membuat folder '$clean'." }
    target
  }

  fun createFile(parent: File, name: String, content: String = ""): Result<File> = runCatching {
    val clean = validateName(name)
    val target = resolveInsideRoot(File(parent, clean))
    check(!target.exists()) { "Berkas '$clean' sudah ada." }
    target.writeText(content)
    target
  }

  fun readText(file: File): Result<String> = runCatching {
    val safe = resolveInsideRoot(file)
    require(safe.isFile) { "Bukan berkas teks." }
    check(safe.length() <= 512 * 1024) { "Ukuran berkas melebihi 512 KB." }
    safe.readText()
  }

  fun writeText(file: File, content: String): Result<Unit> = runCatching {
    resolveInsideRoot(file).writeText(content)
  }

  fun delete(target: File): Result<Unit> = runCatching {
    val safe = resolveInsideRoot(target)
    if (safe.canonicalFile == rootDir.canonicalFile) {
      throw SecurityException("Direktori root privat tidak boleh dihapus.")
    }
    val ok = if (safe.isDirectory) safe.deleteRecursively() else safe.delete()
    check(ok) { "Gagal menghapus '${safe.name}'." }
  }

  private fun validateName(raw: String): String {
    val trimmed = raw.trim()
    require(trimmed.isNotEmpty() && trimmed != "." && trimmed != "..") { "Nama tidak valid." }
    require(!trimmed.contains('/') && !trimmed.contains('\\')) { "Nama tidak boleh mengandung '/' atau '\\'." }
    return trimmed
  }
}
