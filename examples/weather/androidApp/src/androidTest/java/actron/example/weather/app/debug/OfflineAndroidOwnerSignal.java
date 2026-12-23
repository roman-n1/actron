package actron.example.weather.app.debug;

import android.os.FileObserver;
import java.io.File;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Test-only local owner input, deliberately separate from the TLS viewer's protocol. */
final class OfflineAndroidOwnerSignal {
    static void await(File folder, String name) throws InterruptedException {
        final CountDownLatch arrived = new CountDownLatch(1);
        final File marker = new File(folder, name);
        final FileObserver observer = new FileObserver(folder.getAbsolutePath(),
                FileObserver.CREATE | FileObserver.MOVED_TO | FileObserver.CLOSE_WRITE) {
            @Override
            public void onEvent(int event, String path) {
                if (name.equals(path)) arrived.countDown();
            }
        };
        observer.startWatching();
        try {
            // Handles a local decision arriving before the watcher was registered.
            if (marker.isFile()) arrived.countDown();
            if (!arrived.await(20, TimeUnit.SECONDS) || !marker.isFile()) {
                throw new AssertionError("Synthetic owner decision did not arrive: " + name);
            }
        } finally {
            observer.stopWatching();
        }
    }

    private OfflineAndroidOwnerSignal() {}
}
