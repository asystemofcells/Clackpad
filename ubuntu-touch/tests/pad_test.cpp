// The Clackpad app's pages (Pad.qml) with their real host: typing, notes, copying, settings and saving.
#include "rig.h"

#include <QClipboard>
#include <QGuiApplication>

class PadTest : public QObject {
    Q_OBJECT

    QTemporaryDir dir;

    static QString read(const QString &file)
    {
        QFile f(file);
        return f.open(QIODevice::ReadOnly) ? QString::fromUtf8(f.readAll()) : QString();
    }
    static QStringList files(const QString &folder) { return QDir(folder).entryList({"*.txt"}, QDir::Files, QDir::Name); }

private slots:
    void aNoteIsTypedSavedAndOpenedAgain()
    {
        const QString folder = dir.filePath("a");
        {
            App app(folder);
            QCOMPARE(app.view.status(), QQuickView::Ready);
            QTRY_VERIFY_WITH_TIMEOUT(app.engine.isReady(), 20000);
            QVERIFY(files(folder + "/notes").isEmpty());
            app.type("so teh cat ");
            QCOMPARE(app.text(), QStringLiteral("So the cat "));
            app.type("\nok");
            QCOMPARE(app.text(), QStringLiteral("So the cat \nOk"));
            QTRY_COMPARE(files(folder + "/notes").size(), 1);
            QTRY_COMPARE(read(folder + "/notes/" + files(folder + "/notes").value(0)), QStringLiteral("So the cat \nOk"));
            QVERIFY(!app.item("toast")->isVisible());
        }
        App again(folder);
        QCOMPARE(again.text(), QStringLiteral("So the cat \nOk"));
        QCOMPARE(again.view.rootObject()->property("cursor").toInt(), 14);
    }
    void moreThanOneNote()
    {
        const QString folder = dir.filePath("notes");
        {
            App app(folder);
            QVERIFY(QTest::qWaitForWindowExposed(&app.view));
            app.type("first");
            QVERIFY(app.click("notesButton")); // saves what is open
            QCOMPARE(app.sheet(), QStringLiteral("notes"));
            QCOMPARE(app.notes.list().size(), 1);
            QTest::qWait(20);
            QVERIFY(findItem(app.item("notesSheet"), "sheetAction"));
            QMetaObject::invokeMethod(app.item("notesSheet"), "act");
            QCOMPARE(app.sheet(), QString());
            QCOMPARE(app.text(), QString());
            app.type("second\nwith more");
            QVERIFY(app.click("notesButton"));
            QCOMPARE(app.notes.list().size(), 2);
            QCOMPARE(app.notes.list().value(0).toMap().value("title").toString(), QStringLiteral("Second"));
            QCOMPARE(app.notes.list().value(0).toMap().value("preview").toString(), QStringLiteral("With more"));
            QTRY_VERIFY(app.item("note_1"));
            QVERIFY(app.click("note_1"));
            QCOMPARE(app.text(), QStringLiteral("First"));

            // Deleting the open one goes to the next, and Undo comes back to it.
            QVERIFY(app.click("notesButton"));
            QTRY_VERIFY(app.item("removeNote_1"));
            QVERIFY(app.click("removeNote_1"));
            QCOMPARE(app.text(), QStringLiteral("Second\nWith more"));
            QCOMPARE(files(folder + "/notes").size(), 1);
            QTRY_VERIFY(app.item("undo")->isVisible());
            QVERIFY(app.click("undo"));
            QCOMPARE(app.text(), QStringLiteral("First"));
            QCOMPARE(files(folder + "/notes").size(), 2);
            QCOMPARE(app.notes.list().value(1).toMap().value("title").toString(), QStringLiteral("First"));
        }
        App again(folder); // on the note that was open, not the newest
        QCOMPARE(again.text(), QStringLiteral("First"));
        for (int i = 0; i < 5; ++i) again.engine.backspace();
        QTRY_COMPARE(files(folder + "/notes").size(), 1); // an empty note leaves no file
    }
    void copyAndPaste()
    {
        App app(dir.filePath("b"));
        QVERIFY(QTest::qWaitForWindowExposed(&app.view));
        app.type("hello");
        QVERIFY(app.click("copyButton"));
        QCOMPARE(QGuiApplication::clipboard()->text(), QStringLiteral("Hello"));
        QGuiApplication::clipboard()->setText(QStringLiteral(" there"));
        QVERIFY(app.click("pasteButton"));
        QCOMPARE(app.text(), QStringLiteral("Hello there"));
        QMetaObject::invokeMethod(app.item("page"), "select", Q_ARG(int, 0), Q_ARG(int, 5));
        QVERIFY(app.click("copyButton"));
        QCOMPARE(QGuiApplication::clipboard()->text(), QStringLiteral("Hello"));
        QVERIFY(app.user.clips().isEmpty());
        QVERIFY(QTest::qWaitForWindowActive(&app.view)); // in front, so the clipboard may be looked at
        app.user.setKeepClips(true);
        QGuiApplication::clipboard()->setText(QStringLiteral("from another app"));
        QTRY_COMPARE(app.user.clips().size(), 1);
    }
    void movingTheCaretMovesTheEngine()
    {
        App app(dir.filePath("c"));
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
        App app(dir.filePath("d"));
        app.type("ok ");
        for (const char *emoji : {"\xF0\x9F\x98\x80", "\xE2\x9D\xA4\xEF\xB8\x8F", "\xF0\x9F\x87\xAE\xF0\x9F\x87\xB3"}) { // a face, a red heart, a flag
            app.engine.putEmoji(QString::fromUtf8(emoji));
            QCOMPARE(app.text(), QStringLiteral("Ok ") + QString::fromUtf8(emoji));
            app.engine.backspace();
            QCOMPARE(app.text(), QStringLiteral("Ok "));
            QCoreApplication::processEvents();
        }
        app.type("a");
        QCOMPARE(app.text(), QStringLiteral("Ok a"));
    }
    void aSnippetIsMadeAndUsed()
    {
        App app(dir.filePath("e"));
        QVERIFY(QTest::qWaitForWindowExposed(&app.view));
        QTRY_VERIFY_WITH_TIMEOUT(app.engine.isReady(), 20000);
        app.type("so ");
        QVERIFY(app.click("settingsButton"));
        QTRY_VERIFY(app.item("snippets"));
        QVERIFY(app.click("snippets"));
        QCOMPARE(app.sheet(), QStringLiteral("snippets"));
        QMetaObject::invokeMethod(app.item("snippetsSheet"), "act");
        QCOMPARE(app.sheet(), QStringLiteral("snippet"));
        QVERIFY(!app.engine.wantsCapital()); // a shortcut is taken as typed
        app.type("/teh");
        app.engine.enter(); // on to the text
        app.type("the {time");
        QVERIFY(app.click("token_cursor"));
        QCOMPARE(app.item("snippetText")->property("text").toString(), QStringLiteral("The {time{cursor}"));
        app.engine.enter();
        QCOMPARE(app.sheet(), QStringLiteral("snippets"));
        QCOMPARE(app.user.snippetLines(), QStringLiteral("/teh=The {time{cursor}\n"));
        QCOMPARE(app.text(), QStringLiteral("So ")); // the note was not written into
        QVERIFY(app.user.saveSnippet("/teh", "/teh", "x{cursor}y"));
        app.type("/teh ");
        QCOMPARE(app.text(), QStringLiteral("So xy "));
        app.type("z");
        QCOMPARE(app.text(), QStringLiteral("So xzy "));
    }
    void theSettingsAndTheWayBack()
    {
        App app(dir.filePath("f"));
        QVERIFY(QTest::qWaitForWindowExposed(&app.view));
        const qreal height = app.item("board")->height();
        QVERIFY(app.click("settingsButton"));
        QTRY_VERIFY(app.item("height_116"));
        QVERIFY(app.click("height_116"));
        QVERIFY(app.item("board")->height() > height * 1.1);
        QVERIFY(app.click("look_chalk"));
        QCOMPARE(app.view.rootObject()->property("color").value<QColor>(), QColor("#f7f5ef"));
        QVERIFY(app.click("learning"));
        QVERIFY(!app.user.learning());
        QVERIFY(app.click("words"));
        QCOMPARE(app.sheet(), QStringLiteral("words"));
        QTest::keyClick(&app.view, Qt::Key_Escape);
        QCOMPARE(app.sheet(), QStringLiteral("settings"));
        QTest::keyClick(&app.view, Qt::Key_Escape);
        QCOMPARE(app.sheet(), QString());
    }
    void aKeyboardThatIsPluggedInTypesToo()
    {
        App app(dir.filePath("g"));
        QVERIFY(QTest::qWaitForWindowActive(&app.view));
        QTRY_VERIFY_WITH_TIMEOUT(app.engine.isReady(), 20000);
        for (const char c : QByteArray("so teh cat")) QTest::keyClick(&app.view, c);
        QCOMPARE(app.text(), QStringLiteral("so the cat"));
        QTest::keyClick(&app.view, Qt::Key_Backspace);
        QTest::keyClick(&app.view, Qt::Key_Return);
        QCOMPARE(app.text(), QStringLiteral("so the ca\n"));
    }
    void aPageCanBeHandedOn()
    {
        App app(dir.filePath("h"));
        QVERIFY(QTest::qWaitForWindowExposed(&app.view));
        const QUrl file = app.host.exportFile(QStringLiteral("  Caf\u00e9: notes / 1\nmore"));
        QCOMPARE(file.fileName(), QStringLiteral("Caf\u00e9 notes 1.txt"));
        QCOMPARE(read(file.toLocalFile()), QStringLiteral("  Caf\u00e9: notes / 1\nmore"));
        QCOMPARE(app.host.exportFile("???").fileName(), QStringLiteral("Clackpad.txt"));
        QVERIFY(!QFile::exists(file.toLocalFile())); // only the last one is kept
        app.type("hello");
        QVERIFY(app.click("shareButton"));
        QTRY_VERIFY(app.item("share_0"));
        QVERIFY(app.click("share_0"));
        // With the Content Hub's module the list of apps comes up; without it the page says so and stays.
#ifdef CLACKPAD_TEST_CONTENT_HUB
        QCOMPARE(app.sheet(), QStringLiteral("share"));
        QVERIFY(app.item("peers"));
#else
        if (app.sheet() != QStringLiteral("share")) QTRY_VERIFY(app.item("toast")->isVisible());
#endif
        QCOMPARE(app.text(), QStringLiteral("Hello"));
    }
    void aNoteThatCannotBeSavedSaysSo()
    {
        QFile blocker(dir.filePath("blocker"));
        QVERIFY(blocker.open(QIODevice::WriteOnly));
        App app(dir.filePath("blocker"));
        app.type("x");
        QTRY_VERIFY(app.item("toast")->isVisible());
    }
};

QTEST_MAIN(PadTest)
#include "pad_test.moc"
