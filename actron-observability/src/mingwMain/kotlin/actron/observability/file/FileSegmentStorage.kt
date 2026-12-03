@file:OptIn(ExperimentalForeignApi::class, UnsafeNumber::class)

package actron.observability.file

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UnsafeNumber
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKStringFromUtf16
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.wcstr
import platform.posix.EEXIST
import platform.posix._S_IFMT
import platform.posix._S_IFREG
import platform.posix._stat64
import platform.posix._wclosedir
import platform.posix._wfopen
import platform.posix._wmkdir
import platform.posix._wopendir
import platform.posix._wreaddir
import platform.posix._wremove
import platform.posix._wstat64
import platform.posix.errno
import platform.posix.fclose
import platform.posix.ferror
import platform.posix.fflush
import platform.posix.fread
import platform.posix.fwrite

/**
 * Segments as files of [directory], created when absent, using the Windows CRT wide-character paths.
 */
actual class FileSegmentStorage actual constructor(
    private val directory: String,
) : SegmentStorage {
    init {
        if (_wmkdir(directory.wcstr) != 0) {
            require(errno == EEXIST) { "[Actron] Cannot create directory $directory (errno $errno)" }
            val existing = requireNotNull(_wopendir(directory.wcstr)) { "[Actron] Not an accessible directory: $directory (errno $errno)" }
            _wclosedir(existing)
        }
    }

    actual override fun list(): List<SegmentInfo> {
        val dir = _wopendir(directory.wcstr) ?: return emptyList()
        try {
            val infos = mutableListOf<SegmentInfo>()
            while (true) {
                val entry = _wreaddir(dir) ?: break
                val name = entry.pointed.d_name.toKStringFromUtf16()
                memScoped {
                    val info = alloc<_stat64>()
                    if (_wstat64(path(name).wcstr, info.ptr) == 0 && (info.st_mode.toInt() and _S_IFMT) == _S_IFREG) {
                        infos += SegmentInfo(name, info.st_size.toLong(), info.st_mtime * 1000)
                    }
                }
            }
            return infos
        } finally {
            _wclosedir(dir)
        }
    }

    actual override fun read(name: String): ByteArray {
        val file = _wfopen(path(name).wcstr, "rb".wcstr) ?: throw IllegalStateException("[Actron] Cannot open ${path(name)} (errno $errno)")
        try {
            val chunks = mutableListOf<ByteArray>()
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = buffer.usePinned { fread(it.addressOf(0), 1u, buffer.size.convert(), file) }.toInt()
                if (read <= 0) break
                chunks += buffer.copyOf(read)
            }
            check(ferror(file) == 0) { "[Actron] Cannot read ${path(name)} (errno $errno)" }
            val total = chunks.sumOf { it.size }
            val bytes = ByteArray(total)
            var offset = 0
            for (chunk in chunks) {
                chunk.copyInto(bytes, offset)
                offset += chunk.size
            }
            return bytes
        } finally {
            fclose(file)
        }
    }

    actual override fun delete(name: String) {
        _wremove(path(name).wcstr)
    }

    actual override fun append(name: String): SegmentOutput =
        object : SegmentOutput {
            private val file = _wfopen(path(name).wcstr, "ab".wcstr) ?: throw IllegalStateException("[Actron] Cannot open ${path(name)} for appending (errno $errno)")

            override fun write(bytes: ByteArray) {
                if (bytes.isEmpty()) return
                val written = bytes.usePinned { fwrite(it.addressOf(0), 1u, bytes.size.convert(), file) }.toInt()
                check(written == bytes.size) { "[Actron] Wrote $written of ${bytes.size} bytes to ${path(name)}" }
            }

            override fun flush() {
                check(fflush(file) == 0) { "[Actron] Cannot flush ${path(name)} (errno $errno)" }
            }

            override fun close() {
                check(fclose(file) == 0) { "[Actron] Cannot close ${path(name)} (errno $errno)" }
            }
        }

    private fun path(name: String): String = "$directory/$name"
}
