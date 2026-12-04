package actron.observability.file

/**
 * No built-in filesystem storage for these targets: use [InMemorySegmentStorage], or a [SegmentStorage] over the platform's own storage.
 */
actual class FileSegmentStorage actual constructor(
    directory: String,
) : SegmentStorage {
    init {
        throw UnsupportedOperationException("[Actron] FileSegmentStorage is not available on this target. Use InMemorySegmentStorage or a SegmentStorage of your own.")
    }

    actual override fun list(): List<SegmentInfo> = throw UnsupportedOperationException()

    actual override fun read(name: String): ByteArray = throw UnsupportedOperationException()

    actual override fun delete(name: String): Unit = throw UnsupportedOperationException()

    actual override fun append(name: String): SegmentOutput = throw UnsupportedOperationException()
}
