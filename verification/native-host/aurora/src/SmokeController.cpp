#include "SmokeController.h"

#include <cstdint>

extern "C" std::int32_t actron_native_smoke(void);

void SmokeController::Worker::run()
{
    result = actron_native_smoke();
}

SmokeController::SmokeController(QObject *parent) : QObject(parent)
{
    connect(&worker_, &QThread::finished, this, [this] {
        // Join before reading the worker result or allowing another run.
        worker_.wait();
        result_ = worker_.result;
        status_ = result_ == 0 ? Passed : Failed;
        emit changed();
    }, Qt::QueuedConnection);
}

SmokeController::~SmokeController()
{
    worker_.wait();
}

void SmokeController::run()
{
    if (status_ == Running) return;
    status_ = Running;
    emit changed();
    worker_.start();
}
