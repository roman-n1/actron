#include "InspectorAdapter.h"

#include <QCoreApplication>
#include <QMetaObject>
#include <cassert>
#include <cstring>
#include <string>

constexpr auto first = "9007199254740992";
constexpr auto second = "9007199254740993";

// A C ABI test double, not a simulator of the Kotlin reducer or proof that
// the Actron backend is linked. The source of each visible frame is the callback.
struct Fixture {
    std::string lastId;
    unsigned calls = 0;
};

extern "C" int dispatchFixture(
    void *session, ActronInspectorAction action, const char *id, ActronPublishInspector publish, void *context
) {
    auto &fixture = *static_cast<Fixture *>(session);
    ++fixture.calls;
    if (action == ActronSelectFrame) {
        fixture.lastId = id;
        if (std::strcmp(id, first) == 0) publish(context, first, first, R"({"screen":"first"})");
        else if (std::strcmp(id, second) == 0) publish(context, second, second, R"({"screen":"second"})");
        else return 1;
    } else if (action == ActronReturnToLive) {
        publish(context, second, "", "");
    } else {
        publish(context, second, second, R"({"screen":"second"})");
    }
    return 0;
}

int main(int argc, char **argv) {
    QCoreApplication app(argc, argv);
    Fixture fixture;
    InspectorAdapter adapter(dispatchFixture, &fixture);
    unsigned changes = 0;
    QObject::connect(&adapter, &InspectorAdapter::projectionChanged, [&] {
        assert(adapter.selectedId() == first || adapter.selectedId() == second);
        if (!adapter.previewId().isEmpty()) assert(adapter.selectedId() == adapter.previewId());
        ++changes;
    });
    const auto select = [&](const QVariant &value) {
        bool ok = false;
        const auto invoked = QMetaObject::invokeMethod(
            &adapter, "select", Qt::DirectConnection, Q_RETURN_ARG(bool, ok), Q_ARG(QVariant, value)
        );
        assert(invoked);
        return ok;
    };

    assert(select(QString::fromLatin1(first)));
    assert(fixture.lastId == first && adapter.property("selectedId").toString() == first);
    assert(select(QString::fromLatin1(second)));
    assert(fixture.lastId == second && adapter.property("selectedId").toString() == second);
    assert(adapter.property("previewJson").toString() == R"({"screen":"second"})");
    for (const auto &invalid : {QVariant(9007199254740992.0), QVariant(QStringLiteral("42e0")),
                                QVariant(QStringLiteral("01")), QVariant(QStringLiteral("1\0" "9"))}) {
        assert(!select(invalid));
    }
    assert(fixture.calls == 2 && changes == 2);
    assert(!select(QStringLiteral("42")));
    assert(adapter.selectedId() == second && changes == 2);
    assert(adapter.returnToLive() && adapter.previewId().isEmpty() && adapter.selectedId() == second);
    assert(adapter.previewSelected() && adapter.previewId() == second && changes == 4);
    assert(adapter.previewSelected() && changes == 4);
}
