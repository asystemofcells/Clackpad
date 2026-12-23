#pragma once

#include "BoardArt.h"
#include "KeyboardEngine.h"
#include "Notes.h"
#include "PadHost.h"

#include <QQmlContext>
#include <QQuickItem>
#include <QQuickItemGrabResult>
#include <QQuickView>
#include <QtTest>

/// Items made by a Repeater are not QObject children, so findChild() misses them.
inline QQuickItem *findItem(QQuickItem *root, const QString &name)
{
    if (root->objectName() == name) return root;
    for (QQuickItem *child : root->childItems())
        if (QQuickItem *found = findItem(child, name)) return found;
    return nullptr;
}

/// What the window shows. QQuickWindow::grabWindow() has nothing to give on the offscreen platform.
inline QImage picture(QQuickView &view)
{
    const auto grab = view.rootObject()->grabToImage();
    if (!grab || !QTest::qWaitFor([&grab] { return !grab->image().isNull(); }, 5000)) return QImage();
    return grab->image();
}

/// The Clackpad app as main.cpp puts it together, with its files in `folder`.
struct App {
    UserData user;
    PadHost host;
    Notes notes;
    KeyboardEngine engine;
    QQuickView view;

    explicit App(const QString &folder, const QSize &size = QSize(400, 700))
        : user(folder + "/config"), host(folder + "/export"), notes(folder + "/notes"), engine(&host, QStringLiteral(CLACKPAD_TEST_DATA_DIR), &user)
    {
        registerBoardArt();
        QQmlContext *const c = view.rootContext();
        c->setContextProperty("clackpadEngine", &engine);
        c->setContextProperty("clackpadUser", &user);
        c->setContextProperty("padHost", &host);
        c->setContextProperty("padNotes", &notes);
        view.setResizeMode(QQuickView::SizeRootObjectToView);
        view.resize(size);
        view.setSource(QUrl::fromLocalFile(QStringLiteral(CLACKPAD_TEST_QML_DIR "/Pad.qml")));
        view.show();
    }
    QString text() const { return view.rootObject()->property("text").toString(); }
    QString sheet() const { return view.rootObject()->property("sheet").toString(); }
    void type(const QString &s)
    {
        for (const QChar c : s) {
            if (c == ' ') engine.space();
            else if (c == '\n') engine.enter();
            else engine.typeText(engine.wantsCapital() ? QString(c.toUpper()) : QString(c));
        }
    }
    QQuickItem *item(const QString &name) const { return findItem(view.rootObject(), name); }
    bool click(const QString &name)
    {
        QQuickItem *const i = item(name);
        if (!i || !i->isVisible()) {
            qWarning() << "nothing to tap called" << name;
            return false;
        }
        QTest::mouseClick(&view, Qt::LeftButton, Qt::NoModifier, i->mapToScene(QPointF(i->width() / 2, i->height() / 2)).toPoint());
        return true;
    }
};
