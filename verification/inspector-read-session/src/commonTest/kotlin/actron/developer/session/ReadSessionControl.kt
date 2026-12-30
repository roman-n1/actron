package actron.developer.session

/** Shared bounded control protocol; observation payload formats are endpoint-specific. */
internal object ReadSessionControl {
    const val VERSION_REQUEST_BYTES = 4
    const val NEXT_CODE = 1
    const val DENIED_CODE = 0
    const val PENDING_CODE = 1
    const val ATTACHED_CODE = 2

    fun encodeVersion(version: Int): ByteArray = ByteArray(VERSION_REQUEST_BYTES) { index -> (version ushr ((3 - index) * 8)).toByte() }

    fun decodeVersion(frame: ByteArray): Int {
        require(frame.size == VERSION_REQUEST_BYTES)
        var version = 0
        for (byte in frame) version = (version shl 8) or (byte.toInt() and 0xff)
        return version
    }

    fun next(): ByteArray = byteArrayOf(NEXT_CODE.toByte())

    fun validNext(frame: ByteArray): Boolean = frame.size == 1 && frame[0].toInt() == NEXT_CODE
}
