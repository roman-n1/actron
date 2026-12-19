#include "SmokeController.h"

#include <QCoreApplication>
#include <QTimer>

int main(int argc, char **argv)
{
    QCoreApplication app(argc, argv);
    SmokeController smoke;
    int passes = 0;
    QObject::connect(&smoke, &SmokeController::changed, &app, [&] {
        if (smoke.status() == SmokeController::Running) return;
        if (smoke.status() != SmokeController::Passed || smoke.result() != 0) {
            app.exit(1); return;
        }
        if (++passes == 2) app.exit(0);
        else smoke.run();
    });
    QTimer::singleShot(5000, &app, [&] { app.exit(2); });
    smoke.run();
    return app.exec();
}
