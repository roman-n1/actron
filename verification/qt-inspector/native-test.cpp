#include "InspectorAdapter.h"
#include "InspectorNative.h"

#include <QCoreApplication>
#include <QFile>
#include <QJsonDocument>
#include <QJsonObject>
#include <QMetaObject>

#include <limits>
#include <memory>

static int dispatch(void *session, ActronInspectorAction action, const char *id,
    ActronPublishInspector publish, void *context) {
    return actron_verify_inspector_dispatch(session, static_cast<int>(action), id, publish, context);
}

static bool invokeSelect(InspectorAdapter &adapter, const QString &id) {
    bool result = false;
    return QMetaObject::invokeMethod(&adapter, "select", Q_RETURN_ARG(bool, result),
        Q_ARG(QVariant, QVariant(id))) && result;
}

static bool assertReplay(const QByteArray &bytes, const QString &first, const QString &second,
    const QByteArray &firstSnapshot, const QByteArray &secondSnapshot) {
    if (bytes.size() > std::numeric_limits<int>::max()) return false;
    const std::unique_ptr<void, decltype(&actron_verify_inspector_close)> session(
        actron_verify_inspector_open(bytes.constData(), static_cast<int>(bytes.size())),
        actron_verify_inspector_close);
    if (!session) return false;
    InspectorAdapter adapter(dispatch, session.get());
    if (!invokeSelect(adapter, first) || adapter.previewId() != first
        || adapter.previewJson().toUtf8() != firstSnapshot) return false;
    if (!invokeSelect(adapter, second) || adapter.previewId() != second
        || adapter.previewJson().toUtf8() != secondSnapshot) return false;
    if (invokeSelect(adapter, QStringLiteral("9223372036854775807"))
        || adapter.selectedId() != second || adapter.previewId() != second) return false;
    if (!adapter.returnToLive() || adapter.selectedId() != second
        || !adapter.previewId().isEmpty() || !adapter.previewJson().isEmpty()) return false;
    return adapter.previewSelected() && adapter.previewId() == second
        && adapter.previewJson().toUtf8() == secondSnapshot;
}

int main(int argc, char **argv) {
    const QCoreApplication app(argc, argv);
    // The true native boundary reports invalid input without allocating a session.
    if (actron_verify_inspector_open(nullptr, 1) || actron_verify_inspector_open("x", 0)
        || actron_verify_inspector_open("x", 8 * 1024 * 1024 + 1)
        || actron_verify_inspector_open("not a recording", 15)) return 6;
    actron_verify_inspector_close(nullptr);
    const QByteArray fixture = R"({
      "schema":"actron.verification.weather-screen/1",
      "metadata":{"projectName":"Actron","exportedAt":"2026-01-01T00:00:00Z"},
      "entries":[
        {"id":9007199254740992,"machine":{"id":1,"name":"Search"},"branch":0,
         "at":"2026-01-01T00:00:00Z","details":{"input":"Retry","source":"User","outcome":"Transition","before":[],"after":[]},
         "snapshot":{"result":"loading"}},
        {"id":9007199254740993,"machine":{"id":1,"name":"Search"},"branch":0,
         "at":"2026-01-01T00:00:01Z","details":{"input":"Loaded","source":"User","outcome":"Transition","before":[],"after":[]},
         "snapshot":{"result":"done"}}
      ]})";
    if (!assertReplay(fixture, QStringLiteral("9007199254740992"), QStringLiteral("9007199254740993"),
        R"({"result":"loading"})", R"({"result":"done"})")) return 1;

    if (argc != 1) {
        if (argc != 2) return 2;
        QFile file(QString::fromLocal8Bit(argv[1]));
        if (!file.open(QIODevice::ReadOnly)) return 2;
        // The real Retry fixture is decoded by Kotlin; Qt never parses its numeric IDs.
        // The canonical JVM fixture tests check original frame IDs and snapshots.
        auto bytes = file.readAll();
        const std::unique_ptr<void, decltype(&actron_verify_inspector_close)> session(
            actron_verify_inspector_open(bytes.constData(), bytes.size()), actron_verify_inspector_close);
        if (!session) return 3;
        InspectorAdapter adapter(dispatch, session.get());
        if (!invokeSelect(adapter, QStringLiteral("1")) || adapter.previewId() != QStringLiteral("1")) return 4;
        const auto initial = adapter.previewJson();
        if (QJsonDocument::fromJson(initial.toUtf8()).object().isEmpty()) return 4;
        if (!adapter.returnToLive() || !adapter.previewId().isEmpty()
            || !adapter.previewSelected() || adapter.previewJson() != initial) return 5;
    }
    return 0;
}
