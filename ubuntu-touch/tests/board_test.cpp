// The real KeyboardView.qml and KeyboardEngine, driven by pressing keys: mouse and touch events go into the
// window where the keys are drawn, and a pretend text field shows what came out. No Maliit, no device.
#include "rig.h"

#include <QClipboard>
#include <QGuiApplication>
#include <QJSValue>
#include <QMimeData>
#include <QQmlEngine>

#include <functional>

class FieldHost : public KeyboardHost {
public:
    QString doc;
    int caret = 0;
    int returns = 0;
    bool knowsText = true;

    void insertText(const QString &t) override { doc.insert(caret, t); caret += t.size(); }
    void deleteBackward(int n) override
    {
        const int k = qMin(n, caret);
        doc.remove(caret - k, k);
        caret -= k;
    }
    void pressReturn() override { ++returns; }
    void moveCaret(int steps) override { caret = qBound(0, caret + steps, doc.size()); }
    bool textBefore(QString &t) override { t = doc.left(caret); return knowsText; }
};

// One engine for all tests, so a typo undone in one of them ("teh", "hte") stays uncorrected in the rest.
class BoardTest : public QObject {
    Q_OBJECT

    FieldHost host;
    UserData user; // kept in memory only
    KeyboardEngine *engine = nullptr;
    QQuickView *view = nullptr;
    QQuickItem *board = nullptr;
    QTouchDevice *finger = QTest::createTouchDevice();

    QVariantList keys() const { return board->property("board").value<QJSValue>().toVariant().toMap().value("keys").toList(); }

    /// The middle of a key in window coordinates, by its text or its kind.
    QPoint at(const QString &name) const
    {
        const QQuickItem *area = findItem(board, "keys");
        for (const QVariant &v : keys()) {
            const QVariantMap k = v.toMap();
            if (k["kind"].toString() != name && !(k["kind"].toString() == "char" && k["text"].toString() == name)) continue;
            return area->mapToScene(QPointF(k["capX"].toDouble() + k["capWidth"].toDouble() / 2, k["y"].toDouble() + k["height"].toDouble() / 2)).toPoint();
        }
        qWarning() << "no key" << name << "on layer" << layer();
        return QPoint(-1, -1);
    }
    QString layer() const { return board->property("page").toString(); }
    int shift() const { return board->property("shift").toInt(); }
    void tap(const QString &key) { QTest::mouseClick(view, Qt::LeftButton, Qt::NoModifier, at(key)); }
    void type(const QString &s)
    {
        for (const QChar c : s) tap(c == ' ' ? QStringLiteral("space") : QString(c));
    }
    void glide(const QString &word)
    {
        QTest::mousePress(view, Qt::LeftButton, Qt::NoModifier, at(QString(word[0])));
        for (int i = 1; i < word.size(); ++i) {
            const QPoint a = at(QString(word[i - 1])), b = at(QString(word[i]));
            for (int s = 1; s <= 8; ++s) QTest::mouseMove(view, a + (b - a) * s / 8);
        }
        QTest::mouseRelease(view, Qt::LeftButton, Qt::NoModifier, at(QString(word[word.size() - 1])));
    }
    void field(KeyboardEngine::FieldKind kind = KeyboardEngine::TextField, const ckp::FieldTraits &traits = ckp::FieldTraits(),
               const QString &text = QString())
    {
        host.doc = text;
        host.caret = text.size();
        host.returns = 0;
        host.knowsText = true;
        engine->startField(kind, traits);
    }
    QQuickItem *chip(int i) const { return findItem(board, QStringLiteral("chip_%1").arg(i)); }
    QString panel() const { return board->property("panel").toString(); }
    bool click(const QString &name)
    {
        QQuickItem *const i = findItem(board, name);
        if (!i || !i->isVisible()) {
            qWarning() << "nothing to tap called" << name;
            return false;
        }
        QTest::mouseClick(view, Qt::LeftButton, Qt::NoModifier, i->mapToScene(QPointF(i->width() / 2, i->height() / 2)).toPoint());
        return true;
    }

private slots:
    void initTestCase()
    {
        registerBoardArt();
        engine = new KeyboardEngine(&host, QStringLiteral(CLACKPAD_TEST_DATA_DIR), &user, this);
        view = new QQuickView;
        view->rootContext()->setContextProperty("clackpadEngine", engine);
        view->rootContext()->setContextProperty("clackpadUser", &user);
        view->setResizeMode(QQuickView::SizeRootObjectToView);
        view->resize(400, 300);
        view->setSource(QUrl::fromLocalFile(QStringLiteral(CLACKPAD_TEST_QML_DIR "/KeyboardView.qml")));
        QVERIFY2(view->status() == QQuickView::Ready, "KeyboardView.qml failed to load");
        view->show();
        QVERIFY(QTest::qWaitForWindowExposed(view));
        board = view->rootObject();
        QVERIFY(board);
        QTRY_VERIFY_WITH_TIMEOUT(engine->isReady(), 20000);
        QCOMPARE(int(board->width()), 400);
    }
    void init()
    {
        QTest::qWait(400); // clear of the last test's double-tap window
        field();
    }
    void cleanupTestCase() { delete view; }

    void typesWithCapitalsAndCorrections()
    {
        QCOMPARE(shift(), 1);
        type("so teh cat");
        QCOMPARE(host.doc, QStringLiteral("So the cat"));
        QCOMPARE(shift(), 0);
        type(".  a");
        QCOMPARE(host.doc, QStringLiteral("So the cat.  A"));
    }
    void backspaceUndoesACorrection()
    {
        type("so teh ");
        QCOMPARE(engine->undoWord(), QStringLiteral("teh"));
        tap("back");
        QCOMPARE(host.doc, QStringLiteral("So teh "));
    }
    void theUndoChipUndoesACorrection()
    {
        type("so hte ");
        QVERIFY(chip(0));
        QTest::mouseClick(view, Qt::LeftButton, Qt::NoModifier, chip(0)->mapToScene(QPointF(chip(0)->width() / 2, chip(0)->height() / 2)).toPoint());
        QCOMPARE(host.doc, QStringLiteral("So hte "));
    }
    void suggestionsComeFromTheContext()
    {
        type("thank ");
        QCOMPARE(engine->suggestions().value(0), QStringLiteral("you"));
        QVERIFY(chip(0));
        QTest::mouseClick(view, Qt::LeftButton, Qt::NoModifier, chip(0)->mapToScene(QPointF(chip(0)->width() / 2, chip(0)->height() / 2)).toPoint());
        QCOMPARE(host.doc, QStringLiteral("Thank you "));
    }
    void aGlideTypesOneWordAndNoStrayLetter()
    {
        glide("hello");
        QCOMPARE(host.doc, QStringLiteral("Hello "));
        glide("people");
        QCOMPARE(host.doc, QStringLiteral("Hello people "));
        tap("back");
        QCOMPARE(host.doc, QStringLiteral("Hello "));
    }
    void capsLock()
    {
        type("a ");
        tap("shift");
        tap("shift");
        QCOMPARE(shift(), 2);
        type("bc");
        QCOMPARE(host.doc, QStringLiteral("A BC"));
        tap("shift");
        QCOMPARE(shift(), 0);
        type("d");
        QCOMPARE(host.doc, QStringLiteral("A BCd"));
    }
    void shiftSurvivesNewsFromTheHost()
    {
        type("a b");
        tap("shift");
        QCOMPARE(shift(), 1);
        engine->hostChanged();
        QTest::qWait(400);
        QCOMPARE(shift(), 1);
    }
    void everyLayerCanBeReachedAndLeft()
    {
        tap("layer:symbols1");
        QCOMPARE(layer(), QStringLiteral("symbols1"));
        tap("layer:symbols2");
        QCOMPARE(layer(), QStringLiteral("symbols2"));
        tap("€");
        tap("layer:symbols1");
        tap("5");
        tap("layer:letters");
        QCOMPARE(layer(), QStringLiteral("letters"));
        QCOMPARE(host.doc, QStringLiteral("€5"));
        tap("layer:symbols1");
        tap("!");
        tap("space");
        QCOMPARE(layer(), QStringLiteral("letters"));
    }
    void numberAndPhonePads()
    {
        field(KeyboardEngine::NumberField);
        QCOMPARE(layer(), QStringLiteral("number"));
        type("42");
        tap("back");
        QCOMPARE(host.doc, QStringLiteral("4"));
        tap("enter");
        QCOMPARE(host.returns, 1);
        tap("layer:letters");
        QCOMPARE(layer(), QStringLiteral("letters"));
        field(KeyboardEngine::PhoneField);
        type("+1#");
        QCOMPARE(host.doc, QStringLiteral("+1#"));
    }
    void aPasswordGetsNoHelp()
    {
        ckp::FieldTraits hidden;
        hidden.hidden = true;
        field(KeyboardEngine::TextField, hidden);
        type("teh  ");
        QCOMPARE(host.doc, QStringLiteral("teh  "));
        QVERIFY(engine->suggestions().isEmpty());
        QVERIFY(engine->undoWord().isEmpty());
    }
    void returnIsAKeyNotText()
    {
        type("so wnat");
        tap("enter");
        QCOMPARE(host.returns, 1);
        QCOMPARE(host.doc, QStringLiteral("So want"));
    }
    void backspaceRepeats()
    {
        type("abcdefgh");
        board->setProperty("repeatDelay", 40);
        board->setProperty("repeatInterval", 15);
        QTest::mousePress(view, Qt::LeftButton, Qt::NoModifier, at("back"));
        QTRY_VERIFY(host.doc.isEmpty());
        QTest::mouseRelease(view, Qt::LeftButton, Qt::NoModifier, at("back"));
        type("ab");
        QTest::qWait(120);
        QCOMPARE(host.doc, QStringLiteral("Ab"));
    }
    void holdingAKeyOffersItsAccents()
    {
        type("a caf");
        const QPoint e = at("e");
        QTest::mousePress(view, Qt::LeftButton, Qt::NoModifier, e);
        QTRY_VERIFY(findItem(board, "popup")->isVisible());
        QTest::mouseMove(view, e + QPoint(40, 0));
        QTest::mouseRelease(view, Qt::LeftButton, Qt::NoModifier, e + QPoint(40, 0));
        QCOMPARE(host.doc, QStringLiteral("A café"));
        const QPoint p = at("p"); // at the edge of the board, and let go without sliding
        QTest::mousePress(view, Qt::LeftButton, Qt::NoModifier, p);
        QTRY_VERIFY(findItem(board, "popup")->isVisible());
        QTest::mouseRelease(view, Qt::LeftButton, Qt::NoModifier, p);
        QCOMPARE(host.doc, QStringLiteral("A café0"));
    }
    void slidingOnSpaceMovesTheCaret()
    {
        type("cat");
        const QPoint s = at("space");
        QTest::mousePress(view, Qt::LeftButton, Qt::NoModifier, s);
        for (int x = 0; x >= -75; x -= 5) QTest::mouseMove(view, s + QPoint(x, 0));
        QTest::mouseRelease(view, Qt::LeftButton, Qt::NoModifier, s + QPoint(-75, 0));
        QCOMPARE(host.doc, QStringLiteral("Cat"));
        QCOMPARE(host.caret, 1);
        QTest::qWait(350);
        type("o");
        QCOMPARE(host.doc, QStringLiteral("Coat"));
    }
    void twoThumbsOverlap()
    {
        type("x ");
        const QPoint a = at("a"), l = at("l");
        QTest::touchEvent(view, finger).press(0, a, view);
        QTest::touchEvent(view, finger).stationary(0).press(1, l, view);
        QTest::touchEvent(view, finger).release(0, a, view).stationary(1);
        QTest::touchEvent(view, finger).release(1, l, view);
        QCOMPARE(host.doc, QStringLiteral("X al"));
    }
    void aCaretMovedByTheAppStartsAfresh()
    {
        type("hello wi");
        host.doc = QStringLiteral("hello ");
        host.caret = 6;
        engine->hostChanged();
        QTest::qWait(350);
        type("will ");
        QCOMPARE(host.doc, QStringLiteral("hello will "));
    }
    void aHostThatCannotTellItsTextStillGetsCorrections()
    {
        host.knowsText = false;
        type("so wna");
        engine->hostChanged();
        QTest::qWait(350);
        type("t ");
        QCOMPARE(host.doc, QStringLiteral("So want "));
    }
    void lateNewsAboutOurOwnTypingIsHarmless()
    {
        type("so w");
        const QString old = host.doc;
        engine->hostChanged(); // Maliit reports our own edits back, late
        type("nat ");
        QVERIFY(old != host.doc);
        QCOMPARE(host.doc, QStringLiteral("So want "));
    }
    void itFitsWideAndSmallWindows()
    {
        for (const QSize &size : {QSize(960, 270), QSize(280, 210), QSize(1200, 500)}) {
            view->resize(size);
            QTRY_COMPARE(int(board->width()), size.width());
            const QQuickItem *area = findItem(board, "keys");
            for (const QVariant &v : keys()) {
                const QVariantMap k = v.toMap();
                QVERIFY(k["x"].toDouble() >= 0 && k["x"].toDouble() + k["width"].toDouble() <= area->width() + 0.01);
                QVERIFY(k["y"].toDouble() + k["height"].toDouble() <= area->height() + 0.01);
            }
            field();
            type("ok ");
            QCOMPARE(host.doc, QStringLiteral("Ok "));
        }
        view->resize(400, 300);
        QTRY_COMPARE(int(board->width()), 400);
    }
    void labelsFitTheirKeys()
    {
        const std::function<void(QQuickItem *)> check = [&](QQuickItem *item) {
            const QVariant painted = item->property("paintedWidth");
            if (painted.isValid() && item->isVisible() && !item->property("text").toString().isEmpty()) {
                QVERIFY2(painted.toReal() <= item->parentItem()->width() && item->property("paintedHeight").toReal() <= item->parentItem()->height(),
                         qPrintable(item->property("text").toString() + QStringLiteral(" on ") + layer()));
            }
            for (QQuickItem *child : item->childItems()) check(child);
        };
        for (const QSize &size : {QSize(280, 210), QSize(400, 300), QSize(960, 270)}) {
            view->resize(size);
            QTRY_COMPARE(int(board->width()), size.width());
            for (const char *page : {"letters", "symbols1", "symbols2", "number", "phone"}) {
                board->setProperty("page", page);
                check(findItem(board, "keys"));
            }
        }
        view->resize(400, 300);
        QTRY_COMPARE(int(board->width()), 400);
    }
    void withoutWordListsTheKeysStillType()
    {
        FieldHost plain;
        UserData none;
        KeyboardEngine bare(&plain, QStringLiteral("/nonexistent"), &none);
        QTest::qWait(100);
        QVERIFY(!bare.isReady());
        bare.typeText("a");
        bare.space();
        QCOMPARE(plain.doc, QStringLiteral("a "));
    }
    void undoneAndLearnedWordsAreRemembered()
    {
        QTemporaryDir dir;
        const auto say = [](KeyboardEngine &e, const QString &s) {
            for (const QChar c : s) {
                if (c == ' ') e.space();
                else e.typeText(QString(c));
            }
        };
        FieldHost field1;
        {
            UserData user1(dir.path());
            KeyboardEngine first(&field1, QStringLiteral(CLACKPAD_TEST_DATA_DIR), &user1);
            QTRY_VERIFY_WITH_TIMEOUT(first.isReady(), 20000);
            say(first, "teh ");
            QCOMPARE(field1.doc, QStringLiteral("the "));
            first.backspace();
            QCOMPARE(field1.doc, QStringLiteral("teh "));
            say(first, "zibblequonk zibblequonk zibblequonk ");
        }
        FieldHost field2;
        UserData user2(dir.path());
        KeyboardEngine second(&field2, QStringLiteral(CLACKPAD_TEST_DATA_DIR), &user2);
        QTRY_VERIFY_WITH_TIMEOUT(second.isReady(), 20000);
        say(second, "teh zi");
        QCOMPARE(field2.doc, QStringLiteral("teh zi"));
        QVERIFY(second.suggestions().contains(QStringLiteral("zibblequonk")));
        QCOMPARE(second.words().value(0).toMap().value("word").toString(), QStringLiteral("zibblequonk"));

        // Forgotten here, it is forgotten in the file, and by the other one when it comes to the front.
        FieldHost field3;
        UserData user3(dir.path());
        KeyboardEngine third(&field3, QStringLiteral(CLACKPAD_TEST_DATA_DIR), &user3);
        QTRY_VERIFY_WITH_TIMEOUT(third.isReady(), 20000);
        QTest::qWait(20); // the file times have to differ
        second.forgetWord("zibblequonk");
        second.forgetWord("teh");
        QVERIFY(second.words().isEmpty());
        QCOMPARE(third.words().size(), 2);
        third.wake();
        QVERIFY(third.words().isEmpty());
        say(third, "teh ");
        QCOMPARE(field3.doc, QStringLiteral("the "));
    }
    void settingsAreKeptAndHoldAtOnce()
    {
        QTemporaryDir dir;
        {
            UserData first(dir.path());
            QVERIFY(first.corrections() && first.suggestions() && first.learning() && !first.vibrate() && !first.keepClips());
            first.setCorrections(false);
            first.setLearning(false);
            first.setKeyHeight(116);
            first.setLook("chalk");
            first.addRecentEmoji(QStringLiteral("\U0001F600"));
            QVERIFY(first.saveSnippet("", "/a", "one"));
            QVERIFY(first.saveSnippet("", "/b", "two"));
            QVERIFY(first.saveSnippet("/a", "/c", "three"));
            QVERIFY(!first.saveSnippet("", "two words", "x"));
        }
        UserData second(dir.path());
        QVERIFY(!second.corrections() && second.suggestions() && !second.learning());
        QCOMPARE(second.keyHeight(), 116);
        QCOMPARE(second.look(), QStringLiteral("chalk"));
        QCOMPARE(second.recentEmoji(), QStringList{QStringLiteral("\U0001F600")});
        QCOMPARE(second.snippetLines(), QStringLiteral("/c=three\n/b=two\n"));

        user.setCorrections(false);
        type("so tge ");
        QCOMPARE(host.doc, QStringLiteral("So tge "));
        user.setCorrections(true);
        type("tge ");
        QCOMPARE(host.doc, QStringLiteral("So tge the "));
        user.setSuggestions(false);
        QVERIFY(engine->suggestions().isEmpty());
        user.setSuggestions(true);
        QVERIFY(!engine->suggestions().isEmpty());
    }
    void theLookChangesTheBoard()
    {
        const QImage dark = picture(*view);
        QCOMPARE(dark.size(), view->size());
        for (const char *look : {"ortho", "fast", "vintage", "chalk"}) {
            user.setLook(look);
            QVERIFY2(picture(*view) != dark, look);
            field();
            type("ok ");
            QCOMPARE(host.doc, QStringLiteral("Ok "));
        }
        user.setLook("classic");
        field();
        QTRY_COMPARE(picture(*view), dark);
    }
    void emojiArePutAndRemembered()
    {
        type("so ");
        QVERIFY(click("tools"));
        QCOMPARE(panel(), QStringLiteral("emoji"));
        QTRY_VERIFY(findItem(board, "emoji_2"));
        QVERIFY(click("emoji_2"));
        QVERIFY(click("group_3"));
        QVERIFY(click("emoji_1"));
        QCOMPARE(host.doc, QStringLiteral("So \U0001F602\U0001F431"));
        QCOMPARE(user.recentEmoji(), (QStringList{QStringLiteral("\U0001F431"), QStringLiteral("\U0001F602")}));
        QVERIFY(click("tab_keys"));
        QCOMPARE(panel(), QString());
        QVERIFY(click("tools"));
        QTRY_VERIFY(findItem(board, "emoji_0"));
        QVERIFY(click("emoji_0")); // the recently used come first now
        QCOMPARE(host.doc, QStringLiteral("So \U0001F602\U0001F431\U0001F431"));

        ckp::FieldTraits hidden;
        hidden.hidden = true;
        field(KeyboardEngine::TextField, hidden);
        QCOMPARE(panel(), QString()); // another field: back to the keys
        engine->putEmoji(QStringLiteral("\U0001F600"));
        QCOMPARE(user.recentEmoji().size(), 2); // not from a password
    }
    void snippetsArePickedAndTyped()
    {
        user.saveSnippet("", "/addr", "221B Baker Street");
        user.saveSnippet("", "/sig", "Best,{cursor} Jane");
        type("at ");
        engine->typeText("/");
        type("addr ");
        QCOMPARE(host.doc, QStringLiteral("At 221B Baker Street "));
        QVERIFY(click("tools"));
        QVERIFY(click("tab_snippets"));
        QTRY_VERIFY(findItem(board, "snippet_/sig"));
        QVERIFY(click("snippet_/sig"));
        QCOMPARE(host.doc, QStringLiteral("At 221B Baker Street Best, Jane"));
        QCOMPARE(host.caret, host.doc.size() - 5);
        user.removeSnippet("/addr");
        user.removeSnippet("/sig");
    }
    void clipsAreKeptOnlyWhenAskedFor()
    {
        QClipboard *const clipboard = QGuiApplication::clipboard();
        engine->wake();
        clipboard->setText("before");
        QVERIFY(user.clips().isEmpty());
        QVERIFY(click("tools"));
        QVERIFY(click("tab_clips"));
        QTRY_VERIFY(findItem(board, "switchClipsOn"));
        QVERIFY(click("switchClipsOn"));
        QVERIFY(user.keepClips());
        engine->wake();
        QVERIFY(user.clips().isEmpty()); // copied before it was switched on
        clipboard->setText("a clip");
        clipboard->setText("493817");
        QCOMPARE(user.clips().size(), 2);
        QTRY_VERIFY(findItem(board, "clip_1"));
        QVERIFY(click("clip_1"));
        QCOMPARE(host.doc, QStringLiteral("a clip"));
        QVERIFY(click("clip_0")); // looks like a code: the first tap shows it
        QCOMPARE(host.doc, QStringLiteral("a clip"));
        QVERIFY(click("clip_0"));
        QCOMPARE(host.doc, QStringLiteral("a clip493817"));
        QVERIFY(click("pin_1"));
        QCOMPARE(user.clips().value(0).toMap().value("text").toString(), QStringLiteral("a clip"));
        QTRY_VERIFY(findItem(board, "removeClip_1"));
        QVERIFY(click("removeClip_1"));
        QCOMPARE(user.clips().size(), 1);
        engine->wake();
        QCOMPARE(user.clips().size(), 1); // still on the clipboard, and still removed

        ckp::FieldTraits hidden;
        hidden.hidden = true;
        field(KeyboardEngine::TextField, hidden);
        clipboard->setText("while a password is typed");
        field();
        engine->rest();
        clipboard->setText("while the keyboard is away");
        QCOMPARE(user.clips().size(), 1);
        auto *const secret = new QMimeData;
        secret->setText("from a password manager");
        secret->setData("x-kde-passwordManagerHint", "secret");
        engine->wake();
        QCOMPARE(user.clips().size(), 2);
        clipboard->setMimeData(secret);
        QCOMPARE(user.clips().size(), 2);
        user.setKeepClips(false);
        QVERIFY(user.clips().isEmpty());
    }
    void settingsAreOnTheBoardToo()
    {
        QVERIFY(click("tools"));
        QVERIFY(click("tab_settings"));
        QTRY_VERIFY(findItem(board, "look_fast"));
        QVERIFY(click("look_fast"));
        QCOMPARE(user.look(), QStringLiteral("fast"));
        QVERIFY(click("look_classic"));
        QVERIFY(click("height_116"));
        QCOMPARE(user.keyHeight(), 116);
        QVERIFY(click("height_100"));
        board->setProperty("panel", "");
        field();
        type("flurbish flurbish flurbish ");
        board->setProperty("panel", "words");
        QTRY_VERIFY(findItem(board, "forget_flurbish"));
        QVERIFY(click("forget_flurbish"));
        QTRY_VERIFY(!findItem(board, "forget_flurbish"));
        for (const QVariant &w : engine->words()) QVERIFY(w.toMap().value("word") != "flurbish");
    }
    void panelsFitWideAndSmallWindows()
    {
        for (const QSize &size : {QSize(960, 270), QSize(280, 210)}) {
            view->resize(size);
            QTRY_COMPARE(int(board->width()), size.width());
            for (const char *name : {"emoji", "snippets", "clips", "settings", "words"}) {
                board->setProperty("panel", name);
                const QQuickItem *const loader = findItem(board, "panel");
                QVERIFY(loader->property("item").value<QObject *>());
                QVERIFY(loader->width() > 200 && loader->height() > 100);
                QVERIFY(click("tab_keys"));
                QCOMPARE(panel(), QString());
            }
        }
        view->resize(400, 300);
        QTRY_COMPARE(int(board->width()), 400);
    }
};

QTEST_MAIN(BoardTest)
#include "board_test.moc"
