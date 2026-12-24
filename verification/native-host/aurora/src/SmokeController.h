#ifndef ACTRON_AURORA_SMOKE_CONTROLLER_H
#define ACTRON_AURORA_SMOKE_CONTROLLER_H

#include <QObject>
#include <QThread>

class SmokeController final : public QObject
{
    Q_OBJECT
    Q_PROPERTY(Status status READ status NOTIFY changed)
    Q_PROPERTY(int result READ result NOTIFY changed)

public:
    enum Status { Idle, Running, Passed, Failed };
    Q_ENUM(Status)

    explicit SmokeController(QObject *parent = nullptr);
    ~SmokeController() override;

    Status status() const { return status_; }
    int result() const { return result_; }
    Q_INVOKABLE void run();

signals:
    void changed();

private:
    class Worker final : public QThread {
    public:
        int result = 0;
    private:
        void run() override;
    };

    Worker worker_;
    Status status_ = Idle;
    int result_ = 0;
};

#endif
