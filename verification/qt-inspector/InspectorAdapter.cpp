#include "InspectorAdapter.h"

bool InspectorAdapter::select(const QVariant &frameId) {
    // QVariant preserves the original QML value type, so a rounded Number
    // can't be silently coerced to QString at the invokable boundary.
    if (frameId.userType() != QMetaType::QString) return false;
    const auto id = frameId.toString();
    if (id.isEmpty() || id.size() > 19 || id.at(0) == QLatin1Char('0')) return false;
    for (const auto digit : id) {
        if (digit < QLatin1Char('0') || digit > QLatin1Char('9')) return false;
    }
    // Preserve decimal identifiers as opaque strings for the backend.
    return run(ActronSelectFrame, id.toLatin1().constData());
}

bool InspectorAdapter::run(ActronInspectorAction action, const char *id) {
    struct Result { Projection projection; unsigned callbacks = 0; };
    Result result;
    const auto publish = +[](void *context, const char *selected, const char *preview, const char *json) {
        auto &out = *static_cast<Result *>(context);
        out.projection = {QString::fromUtf8(selected), QString::fromUtf8(preview), QString::fromUtf8(json)};
        ++out.callbacks;
    };
    if (dispatch_(session_, action, id, publish, &result) != 0 || result.callbacks != 1) return false;
    const auto &next = result.projection;
    if (next.selectedId != projection_.selectedId || next.previewId != projection_.previewId
        || next.previewJson != projection_.previewJson) {
        projection_ = next;
        emit projectionChanged();
    }
    return true;
}
