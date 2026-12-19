#include "SmokeController.h"

#include <QGuiApplication>
#include <QQmlContext>
#include <QQuickView>
#include <QScopedPointer>
#include <QtQml/qqml.h>
#include <auroraapp.h>

int main(int argc, char **argv)
{
    QScopedPointer<QGuiApplication> app(Aurora::Application::application(argc, argv));
    app->setOrganizationName(QStringLiteral("io.github.romann1"));
    app->setApplicationName(QStringLiteral("ActronSmoke"));

    SmokeController smoke;
    qmlRegisterUncreatableType<SmokeController>("Actron.Verification", 1, 0,
        "SmokeController", QStringLiteral("Created by the application"));
    QScopedPointer<QQuickView> view(Aurora::Application::createView());
    view->rootContext()->setContextProperty(QStringLiteral("smoke"), &smoke);
    view->setSource(Aurora::Application::pathToMainQml());
    if (view->status() == QQuickView::Error) return 1;
    view->show();
    return app->exec();
}
