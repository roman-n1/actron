@file:OptIn(ExperimentalJsExport::class)

package actron.example.weather.app.debug

private fun bytes(hex: String): ByteArray {
    require(hex.length % 2 == 0)
    return ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}

private fun hex(bytes: ByteArray): String = bytes.joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

@JsExport
fun requestVersion(): String = hex(OfflineObservationControlWire.encodeVersionRequest(OfflineObservationMode.Display.version))

@JsExport
fun readConsent(frame: String): String = OfflineObservationControlWire.decodeAdmission(bytes(frame)).name

@JsExport
fun requestNext(): String = hex(OfflineObservationControlWire.encodeNext())

@JsExport
fun readPacket(frame: String): String =
    when (val packet = OfflineObservationWire.decode(bytes(frame), OfflineObservationMode.Display)) {
        is OfflineObservationPacket.Phase -> error("Unexpected phase packet")
        is OfflineObservationPacket.Drained -> "drained ${packet.through}"
        OfflineObservationPacket.Closed -> "closed"
        is OfflineObservationPacket.Display -> "display ${packet.ordinal} ${packet.bytes.decodeToString()}"
    }
