# Developer-only Desktop Weather receiver

```sh
./gradlew :weather:debugTools:runUsbWeatherInspector
```

The window is idle until you choose **Receive one snapshot**. Only then it
opens an ephemeral IPv4 loopback socket with a 90-second deadline. Keep the
displayed pairing code on the trusted developer workstation. Cancel or
close the window to stop the session. A received recording opens in the
detached, read-only viewer; it cannot resume a running Weather machine.

This slice does not yet include the Android sender or an Android-to-Desktop
demonstration. The launcher and listener are in JVM test output. The JVM
packaging test loads those classes and checks that the regular debugTools
JAR contains the passive frame parser but not the launcher or listener.
