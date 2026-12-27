package actron.example.weather.app.debug;

import java.io.File;
import java.util.concurrent.TimeUnit;

/** Test-only local owner input, deliberately separate from the TLS viewer's protocol. */
final class OfflineAndroidOwnerSignal {
    static void await(File folder, String name) throws InterruptedException {
        final File marker = new File(folder, name);
        final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        // Independent waiters may share the same directory. FileObserver registrations
        // for one inode share a watch descriptor, so stopping one can silence another.
        // The persistent marker is the source of truth; no event delivery is required.
        while (!marker.isFile()) {
            final long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                throw new AssertionError("Synthetic owner decision did not arrive: " + name);
            }
            TimeUnit.NANOSECONDS.sleep(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(25)));
        }
    }

    private OfflineAndroidOwnerSignal() {}
}
