// The real KeyboardView.qml and KeyboardEngine, driven by pressing keys: mouse and touch events go into the
// window where the keys are drawn, and a pretend text field shows what came out. No Maliit, no device.
#include "KeyboardEngine.h"

#include <QGuiApplication>
#include <QJSValue>
#include <QQmlContext>
#include <QQmlEngine>
#include <QQuickItem>
#include <QQuickView>
#include <QtTest>

#include <functional>

/// Items made by a Repeater are not QObject children, so findChild() misses them.
static QQuickItem *findItem(QQuickItem *root, const QString &name)
{
    if (root->objectName() == name) return root;
    for (QQuickItem *child : root->childItems())
        if (QQuickItem *found = findItem(child, name)) return found;
    return nullptr;
}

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

private slots:
    void initTestCase()
    {
        engine = new KeyboardEngine(&host, QStringLiteral(CLACKPAD_TEST_DATA_DIR), QString(), this);
        view = new QQuickView;
        view->rootContext()->setContextProperty("clackpadEngine", engine);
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
        KeyboardEngine bare(&plain, QStringLiteral("/nonexistent"), QString());
        QTest::qWait(100);
        QVERIFY(!bare.isReady());
        bare.typeText("a");
        bare.space();
        QCOMPARE(plain.doc, QStringLiteral("a "));
    }
    void undoneWordsAreRemembered()
    {
        QTemporaryDir dir;
        const QString file = dir.filePath("keyboard.ini");
        FieldHost field1;
        {
            KeyboardEngine first(&field1, QStringLiteral(CLACKPAD_TEST_DATA_DIR), file);
            QTRY_VERIFY_WITH_TIMEOUT(first.isReady(), 20000);
            for (const char *c : {"t", "e", "h"}) first.typeText(c);
            first.space();
            QCOMPARE(field1.doc, QStringLiteral("the "));
            first.backspace();
            QCOMPARE(field1.doc, QStringLiteral("teh "));
        }
        FieldHost field2;
        KeyboardEngine second(&field2, QStringLiteral(CLACKPAD_TEST_DATA_DIR), file);
        QTRY_VERIFY_WITH_TIMEOUT(second.isReady(), 20000);
        for (const char *c : {"t", "e", "h"}) second.typeText(c);
        second.space();
        QCOMPARE(field2.doc, QStringLiteral("teh "));
    }
};

QTEST_MAIN(BoardTest)
#include "board_test.moc"
