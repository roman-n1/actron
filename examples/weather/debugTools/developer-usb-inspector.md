# Developer-only Desktop Weather receiver

```sh
./gradlew :weather:debugTools:runUsbWeatherInspector
```

The window is idle until you choose **Receive one snapshot**. Only then it
opens an ephemeral IPv4 loopback socket with a 90-second deadline. Keep the
displayed pairing code on the trusted developer workstation. Cancel or
close the window to stop the session. A received recording opens in the
detached, read-only viewer; it cannot resume a running Weather machine.

## Android over USB

For a trusted USB-connected Android device or emulator, use the displayed
port in `adb -s DEVICE_SERIAL reverse tcp:PORT tcp:PORT`. In a **debug**
Android build, open **Export** in Inspector, review the redacted preview,
enter the pairing code, and explicitly choose **Send redacted snapshot via
USB**. The Android status only confirms a local write; check the Desktop
viewer for receipt. Use only a trusted workstation. Remove the owned mapping
with `adb -s DEVICE_SERIAL reverse --remove tcp:PORT` when done.

## iOS Simulator

Run the Weather `iosApp` scheme in **Debug** on iOS Simulator in Xcode. Use the
same Mac for the simulator and Desktop receiver; no `adb reverse` is needed.

1. Open **Settings → Debug panel → Export** and review the redacted preview.
2. On Desktop, choose **Receive one snapshot**. Enter the displayed code in
   **Desktop pairing code** within 90 seconds.
3. Choose **Send to Desktop from Simulator**. The notice confirms a local
   write, not receipt; wait for Desktop to open the snapshot read-only.

This route does not support physical iPhones or a LAN. The unsigned Release
Simulator build excludes the sender.

## Packaging

The launcher and listener are in JVM test output. The JVM packaging test
loads both classes and checks that the regular debugTools JAR contains the
passive frame parser but not the launcher or listener.
