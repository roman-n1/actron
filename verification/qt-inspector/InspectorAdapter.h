#pragma once

#include <QObject>
#include <QString>
#include <QVariant>

#include "InspectorTransport.h"

class InspectorAdapter final : public QObject {
    Q_OBJECT
    Q_PROPERTY(QString selectedId READ selectedId NOTIFY projectionChanged)
    Q_PROPERTY(QString previewId READ previewId NOTIFY projectionChanged)
    Q_PROPERTY(QString previewJson READ previewJson NOTIFY projectionChanged)

public:
    // The host owns the backend session; it must outlive the adapter.
    InspectorAdapter(ActronDispatchInspector dispatch, void *session)
        : dispatch_(dispatch), session_(session) {}

    QString selectedId() const { return projection_.selectedId; }
    QString previewId() const { return projection_.previewId; }
    QString previewJson() const { return projection_.previewJson; }

    Q_INVOKABLE bool select(const QVariant &frameId);
    Q_INVOKABLE bool returnToLive() { return run(ActronReturnToLive, ""); }
    Q_INVOKABLE bool previewSelected() { return run(ActronPreviewSelected, ""); }

signals:
    void projectionChanged();

private:
    struct Projection {
        QString selectedId;
        QString previewId;
        QString previewJson;
    };

    bool run(ActronInspectorAction action, const char *id);

    ActronDispatchInspector dispatch_;
    void *session_;
    Projection projection_;
};
