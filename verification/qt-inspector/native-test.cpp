#include "InspectorAdapter.h"
#include "InspectorNative.h"

#include <QGuiApplication>
#include <QQmlContext>
#include <QQmlEngine>
#include <QQmlExpression>
#include <QQuickItem>
#include <QQuickView>
#include <QtTest/QSignalSpy>
#include <QtTest/QTest>
#include <QFile>
#include <QJsonDocument>
#include <QJsonObject>
#include <QMetaObject>
#include <QMetaType>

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

// QML numbers cannot represent both adjacent IDs above 2^53. The QVariant
// boundary must reject a number even when the rounded ID happens to exist.
static bool qmlBool(QQmlContext *context, const QString &source, bool expected) {
    QQmlExpression expression(context, nullptr, source);
    bool undefined = false;
    const auto value = expression.evaluate(&undefined);
    return !undefined && !expression.hasError() && value.userType() == QMetaType::Bool
        && value.toBool() == expected;
}

static bool assertQmlIdBoundary(InspectorAdapter &adapter, const QString &first,
    const QString &second, const QByteArray &firstSnapshot, const QByteArray &secondSnapshot) {
    QQmlEngine engine;
    auto *context = engine.rootContext();
    context->setContextProperty(QStringLiteral("inspector"), &adapter);
    const auto selectString = [&](const QString &id) {
        return qmlBool(context, QStringLiteral("inspector.select('%1')").arg(id), true);
    };
    if (!selectString(first) || adapter.selectedId() != first || adapter.previewId() != first
        || adapter.previewJson().toUtf8() != firstSnapshot) return false;
    if (!selectString(second) || adapter.selectedId() != second || adapter.previewId() != second
        || adapter.previewJson().toUtf8() != secondSnapshot) return false;
    QSignalSpy changes(&adapter, &InspectorAdapter::projectionChanged);
    return changes.isValid()
        && qmlBool(context, QStringLiteral("inspector.select(9007199254740993)"), false)
        && changes.isEmpty() && adapter.selectedId() == second && adapter.previewId() == second
        && adapter.previewJson().toUtf8() == secondSnapshot;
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
        && adapter.previewJson().toUtf8() == secondSnapshot
        && assertQmlIdBoundary(adapter, first, second, firstSnapshot, secondSnapshot);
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
    // Retain the original native host's first-frame and live/re-preview checks.
    if (!invokeSelect(adapter, QStringLiteral("1")) || adapter.previewId() != QStringLiteral("1")) return false;
    const auto initial = adapter.previewJson();
    if (QJsonDocument::fromJson(initial.toUtf8()).object().isEmpty()) return false;
    if (!adapter.returnToLive() || !adapter.previewId().isEmpty()
        || !adapter.previewSelected() || adapter.previewJson() != initial) return false;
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
