// The Clackpad app's page (Pad.qml) with its real host: typing, clearing, copying and saving.
#include "KeyboardEngine.h"
#include "PadHost.h"

#include <QClipboard>
#include <QGuiApplication>
#include <QQmlContext>
#include <QQuickItem>
#include <QQuickView>
#include <QtTest>

/// Items made by a Repeater are not QObject children, so findChild() misses them.
static QQuickItem *findItem(QQuickItem *root, const QString &name)
{
    if (root->objectName() == name) return root;
    for (QQuickItem *child : root->childItems())
        if (QQuickItem *found = findItem(child, name)) return found;
    return nullptr;
}

class PadTest : public QObject {
    Q_OBJECT

    QTemporaryDir dir;

    struct App {
        PadHost host;
        KeyboardEngine engine;
        QQuickView view;

        explicit App(const QString &file) : host(file), engine(&host, QStringLiteral(CLACKPAD_TEST_DATA_DIR), QString())
        {
            view.rootContext()->setContextProperty("clackpadEngine", &engine);
            view.rootContext()->setContextProperty("padHost", &host);
            view.setResizeMode(QQuickView::SizeRootObjectToView);
            view.resize(400, 700);
            view.setSource(QUrl::fromLocalFile(QStringLiteral(CLACKPAD_TEST_QML_DIR "/Pad.qml")));
            view.show();
        }
        QString text() const { return view.rootObject()->property("text").toString(); }
        void type(const QString &s)
        {
            for (const QChar c : s) {
                if (c == ' ') engine.space();
                else engine.typeText(engine.wantsCapital() ? QString(c.toUpper()) : QString(c));
            }
        }
        QQuickItem *item(const char *name) const { return findItem(view.rootObject(), name); }
        void click(const char *name)
        {
            QQuickItem *i = item(name);
            QTest::mouseClick(&view, Qt::LeftButton, Qt::NoModifier, i->mapToScene(QPointF(i->width() / 2, i->height() / 2)).toPoint());
        }
    };

    static QString read(const QString &file)
    {
        QFile f(file);
        return f.open(QIODevice::ReadOnly) ? QString::fromUtf8(f.readAll()) : QString();
    }

private slots:
    void aPageIsTypedSavedAndOpenedAgain()
    {
        const QString file = dir.filePath("a/page.txt");
        {
            App app(file);
            QCOMPARE(app.view.status(), QQuickView::Ready);
            QTRY_VERIFY_WITH_TIMEOUT(app.engine.isReady(), 20000);
            app.type("so teh cat ");
            QCOMPARE(app.text(), QStringLiteral("So the cat "));
            app.engine.enter();
            app.type("ok");
            QCOMPARE(app.text(), QStringLiteral("So the cat \nOk"));
            QTRY_COMPARE(read(file), QStringLiteral("So the cat \nOk"));
            QVERIFY(!app.item("saveProblem")->isVisible());
        }
        App again(file);
        QCOMPARE(again.text(), QStringLiteral("So the cat \nOk"));
        QCOMPARE(again.view.rootObject()->property("cursor").toInt(), 14);
    }
    void copyClearAndUndo()
    {
        App app(dir.filePath("b.txt"));
        QVERIFY(QTest::qWaitForWindowExposed(&app.view));
        app.type("hello");
        app.click("copyButton");
        QCOMPARE(QGuiApplication::clipboard()->text(), QStringLiteral("Hello"));
        app.click("clearButton");
        QCOMPARE(app.text(), QString());
        QVERIFY(app.engine.wantsCapital());
        app.click("clearButton"); // now Undo
        QCOMPARE(app.text(), QStringLiteral("Hello"));
        QGuiApplication::clipboard()->setText(QStringLiteral(" there"));
        app.click("pasteButton");
        QCOMPARE(app.text(), QStringLiteral("Hello there"));
    }
    void movingTheCaretMovesTheEngine()
    {
        App app(dir.filePath("c.txt"));
        QTRY_VERIFY_WITH_TIMEOUT(app.engine.isReady(), 20000);
        app.type("cat 1");
        QQuickItem *page = app.item("page");
        page->setProperty("cursorPosition", 1);
        app.type("o");
        QCOMPARE(app.text(), QStringLiteral("Coat 1"));
        page->setProperty("cursorPosition", 0);
        QVERIFY(app.engine.wantsCapital());
        page->setProperty("cursorPosition", 6);
        app.engine.backspace();
        QCOMPARE(app.text(), QStringLiteral("Coat "));
        QMetaObject::invokeMethod(page, "select", Q_ARG(int, 0), Q_ARG(int, 4));
        app.engine.typeText("d");
        QCOMPARE(app.text(), QStringLiteral("d "));
    }
    void emojiAreRemovedWhole()
    {
        const QString file = dir.filePath("d.txt");
        QFile f(file);
        QVERIFY(f.open(QIODevice::WriteOnly));
        f.write("ok 😀");
        f.close();
        App app(file);
        app.engine.backspace();
        QCOMPARE(app.text(), QStringLiteral("ok "));
    }
    void aPageThatCannotBeSavedSaysSo()
    {
        QFile blocker(dir.filePath("blocker"));
        QVERIFY(blocker.open(QIODevice::WriteOnly));
        App app(dir.filePath("blocker/page.txt"));
        app.type("x");
        QTRY_VERIFY(app.item("saveProblem")->isVisible());
    }
};

QTEST_MAIN(PadTest)
#include "pad_test.moc"
