#include "BoardArt.h"
#include "KeyboardEngine.h"
#include "Notes.h"
#include "PadHost.h"

#include <QDir>
#include <QFont>
#include <QGuiApplication>
#include <QQmlContext>
#include <QQuickView>
#include <QStandardPaths>

int main(int argc, char **argv)
{
    QGuiApplication app(argc, argv);
    // A confined click may only write to the folders named after its package.
    app.setApplicationName(QStringLiteral("clackpad.mdhv"));
    app.setApplicationDisplayName(QStringLiteral("Clackpad"));
    // The system's own font from the start: the Content Hub's page would otherwise switch to it half-way.
    app.setFont(QFont(QStringLiteral("Ubuntu")));

    const QString share = QDir(QCoreApplication::applicationDirPath()).filePath(QStringLiteral("share/clackpad"));
    const QDir data(QStandardPaths::writableLocation(QStandardPaths::AppDataLocation));
    const QDir cache(QStandardPaths::writableLocation(QStandardPaths::CacheLocation));

    // The system keyboard, where it is installed, reads the same folder (ClackpadPlugin.cpp).
    UserData user(QStandardPaths::writableLocation(QStandardPaths::AppConfigLocation));
    PadHost host(cache.filePath(QStringLiteral("export")));
    Notes notes(data.filePath(QStringLiteral("notes")));
    KeyboardEngine engine(&host, share + QStringLiteral("/data"), &user);
    registerBoardArt();

    QQuickView view;
    view.rootContext()->setContextProperty(QStringLiteral("clackpadEngine"), &engine);
    view.rootContext()->setContextProperty(QStringLiteral("clackpadUser"), &user);
    view.rootContext()->setContextProperty(QStringLiteral("padHost"), &host);
    view.rootContext()->setContextProperty(QStringLiteral("padNotes"), &notes);
    view.setResizeMode(QQuickView::SizeRootObjectToView);
    view.setTitle(QStringLiteral("Clackpad"));
    view.setSource(QUrl::fromLocalFile(share + QStringLiteral("/qml/Pad.qml")));
    if (view.status() != QQuickView::Ready) return 1;
    view.show();
    return app.exec();
}
