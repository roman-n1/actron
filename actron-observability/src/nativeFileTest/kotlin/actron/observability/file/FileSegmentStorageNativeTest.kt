@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package actron.observability.file

import platform.posix.rmdir
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class FileSegmentStorageNativeTest {
    @Test
    fun appendedBytesAreVisibleOnReopenAndRegularFilesAreListed() {
        val directory = "actron-storage-${Random.nextLong().toULong().toString(16)}"
        val storage = FileSegmentStorage(directory)
        val name = "журнал"
        try {
            storage.append(name).use { output ->
                output.write(byteArrayOf(1, 2))
                output.flush()
                assertContentEquals(byteArrayOf(1, 2), FileSegmentStorage(directory).read(name))
            }
            storage.append(name).use { it.write(byteArrayOf(3)) }
            val reopened = FileSegmentStorage(directory)
            assertContentEquals(byteArrayOf(1, 2, 3), reopened.read(name))
            val info = reopened.list().single()
            assertEquals(name, info.name)
            assertEquals(3L, info.size)
            assertTrue(info.modified > 0)
            assertFailsWith<IllegalArgumentException> { FileSegmentStorage("$directory/$name") }
            reopened.delete(name)
            assertTrue(reopened.list().isEmpty())
        } finally {
            storage.delete(name)
            rmdir(directory)
        }
    }
}
