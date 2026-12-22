#include "KeyboardEngine.h"
#include "PadHost.h"

#include <QDir>
#include <QGuiApplication>
#include <QQmlContext>
#include <QQuickView>
#include <QStandardPaths>

int main(int argc, char **argv)
{
    QGuiApplication app(argc, argv);
    // A confined click may only write to the folder named after its package.
    app.setApplicationName(QStringLiteral("clackpad.mdhv"));
    app.setApplicationDisplayName(QStringLiteral("Clackpad"));

    const QString share = QDir(QCoreApplication::applicationDirPath()).filePath(QStringLiteral("share/clackpad"));
    const QDir data(QStandardPaths::writableLocation(QStandardPaths::AppDataLocation));
    const QDir config(QStandardPaths::writableLocation(QStandardPaths::AppConfigLocation));

    PadHost host(data.filePath(QStringLiteral("page.txt")));
    KeyboardEngine engine(&host, share + QStringLiteral("/data"), config.filePath(QStringLiteral("keyboard.ini")));

    QQuickView view;
    view.rootContext()->setContextProperty(QStringLiteral("clackpadEngine"), &engine);
    view.rootContext()->setContextProperty(QStringLiteral("padHost"), &host);
    view.setResizeMode(QQuickView::SizeRootObjectToView);
    view.setTitle(QStringLiteral("Clackpad"));
    view.setSource(QUrl::fromLocalFile(share + QStringLiteral("/qml/Pad.qml")));
    if (view.status() != QQuickView::Ready) return 1;
    view.show();
    return app.exec();
}
