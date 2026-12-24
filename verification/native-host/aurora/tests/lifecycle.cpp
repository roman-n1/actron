#include "SmokeController.h"

#include <QCoreApplication>
#include <QSemaphore>
#include <QTimer>
#include <atomic>
#include <cstdint>

namespace {
std::atomic<int> calls{0};
std::atomic<bool> workerThread{false};
QSemaphore entered;
QSemaphore releaseWorker;
}

extern "C" std::int32_t actron_native_smoke(void)
{
    const int call = ++calls;
    workerThread = QThread::currentThread() != QCoreApplication::instance()->thread();
    entered.release();
    // Bound a bad test's shutdown as well as an unexpected duplicate invocation.
    if (!releaseWorker.tryAcquire(1, 2000)) return 99;
    return call == 1 ? 17 : 0;
}

int main(int argc, char **argv)
{
    QCoreApplication app(argc, argv);
    SmokeController smoke;
    if (smoke.status() != SmokeController::Idle) return 1;
    int completions = 0;
    QObject::connect(&smoke, &SmokeController::changed, &app, [&] {
        if (QThread::currentThread() != app.thread()) { app.exit(2); return; }
        if (smoke.status() == SmokeController::Running) return;

        ++completions;
        if (completions == 1) {
            if (smoke.status() != SmokeController::Failed || smoke.result() != 17 || calls != 1) {
                app.exit(3); return;
            }
            smoke.run();
        } else {
            const bool pass = completions == 2 && smoke.status() == SmokeController::Passed &&
                smoke.result() == 0 && calls == 2 && workerThread;
            app.exit(pass ? 0 : 4);
        }
    });
    smoke.run();
    if (smoke.status() != SmokeController::Running || !entered.tryAcquire(1, 2000)) return 5;
    smoke.run();
    if (calls != 1) return 6;
    releaseWorker.release(2);
    QTimer::singleShot(5000, &app, [&] { app.exit(7); });
    return app.exec();
}
