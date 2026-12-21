#include "InspectorAdapter.h"

#include <QGuiApplication>
#include <QQmlContext>
#include <QQuickItem>
#include <QQuickView>
#include <QtTest/QTest>
#include <QFile>
#include <QJsonDocument>
#include <QJsonObject>
#include <QMetaObject>

#include <limits>
#include <memory>

extern "C" {
void *actron_verify_inspector_open(const char *data, int count);
void actron_verify_inspector_close(void *session);
int actron_verify_inspector_dispatch(void *session, int action, const char *id,
    ActronPublishInspector publish, void *context);
}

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

static QQuickItem *sceneItem(QQuickItem *parent, const QString &name) {
    for (auto *child : parent->childItems()) {
        if (child->objectName() == name) return child;
        if (auto *match = sceneItem(child, name)) return match;
    }
    return nullptr;
}

static bool click(QQuickView &view, const QString &name) {
    auto *item = sceneItem(view.rootObject(), name);
    if (!item || !item->isVisible()) return false;
    const auto center = item->mapToScene(QPointF(item->width() / 2, item->height() / 2));
    QTest::mouseClick(&view, Qt::LeftButton, Qt::NoModifier, center.toPoint());
    QCoreApplication::processEvents();
    return true;
}

static bool assertWeatherWindow(const QByteArray &bytes, const QJsonObject &expected,
    const QString &qmlPath) {
    if (bytes.size() > std::numeric_limits<int>::max()) return false;
    const auto id = expected.value(QStringLiteral("id")).toString();
    const auto snapshot = expected.value(QStringLiteral("snapshot")).toObject();
    if (id.isEmpty() || snapshot.isEmpty()) return false;

    const std::unique_ptr<void, decltype(&actron_verify_inspector_close)> session(
        actron_verify_inspector_open(bytes.constData(), static_cast<int>(bytes.size())),
        actron_verify_inspector_close);
    if (!session) return false;
    InspectorAdapter adapter(dispatch, session.get());
    QQuickView view;
    view.rootContext()->setContextProperty(QStringLiteral("inspector"), &adapter);
    view.rootContext()->setContextProperty(QStringLiteral("weatherFrameId"), id);
    view.setSource(QUrl::fromLocalFile(qmlPath));
    if (view.status() != QQuickView::Ready || !view.rootObject()) return false;
    view.show();
    if (!QTest::qWaitForWindowExposed(&view)) return false;
    auto *screen = view.rootObject()->findChild<QQuickItem *>(QStringLiteral("previewScreen"));
    auto *selected = view.rootObject()->findChild<QQuickItem *>(QStringLiteral("selectedFrame"));
    if (!screen || !selected) return false;
    const auto matchesPreview = [&] {
        return adapter.selectedId() == id && adapter.previewId() == id
            && selected->property("text").toString() == id
            && QJsonDocument::fromJson(screen->property("text").toString().toUtf8()).object() == snapshot;
    };
    return click(view, QStringLiteral("Select")) && matchesPreview()
        && click(view, QStringLiteral("Live")) && adapter.previewId().isEmpty()
        && screen->property("text").toString().isEmpty()
        && selected->property("text").toString() == id
        && click(view, QStringLiteral("Re-preview")) && matchesPreview();
}

int main(int argc, char **argv) {
    const QGuiApplication app(argc, argv);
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

    if (argc != 4) return 2;
    QFile file(QString::fromLocal8Bit(argv[1]));
    QFile expected(QString::fromLocal8Bit(argv[2]));
    if (!file.open(QIODevice::ReadOnly) || !expected.open(QIODevice::ReadOnly)) return 3;
    if (!assertWeatherWindow(file.readAll(), QJsonDocument::fromJson(expected.readAll()).object(),
        QString::fromLocal8Bit(argv[3]))) {
        qCritical("Weather Retry Qt Quick select/live/re-preview did not match the Compose-checked fixture");
        return 4;
    }
    return 0;
}
