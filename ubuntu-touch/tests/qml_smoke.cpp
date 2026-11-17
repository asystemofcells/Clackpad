// Loads the REAL qml/KeyboardView.qml (offscreen, Qt 5.15) against a fake
// input context that keeps a simulated text document, then drives the keyboard's
// own handlers. Proves QML+JS wiring and data loading. It does NOT involve Maliit,
// Lomiri, a touch screen or a device.
#include <QGuiApplication>
#include <QQmlContext>
#include <QQmlEngine>
#include <QQuickItem>
#include <QQuickView>
#include <QtTest>

class FakeInputContext : public QObject {
    Q_OBJECT
public:
    QString doc;
    int returns = 0;
    Q_INVOKABLE void sendCommitString(const QString &t) { doc += t; }
    Q_INVOKABLE void deleteBackward(int n) { doc.chop(qMin(n, doc.size())); }
    Q_INVOKABLE void sendReturnKey() { ++returns; }
};

class QmlSmoke : public QObject {
    Q_OBJECT
    FakeInputContext ctx;
    QQuickView view;
    QQuickItem *root = nullptr;

    void call(const char *fn, const QVariant &a) {
        QVERIFY2(QMetaObject::invokeMethod(root, fn, Q_ARG(QVariant, a)), fn);
    }
    void typeText(const QString &s) {
        for (const QChar c : s) {
            if (c == ' ') call("onWordBoundaryTapped", QString(" "));
            else call("onCharacterTapped", QString(c));
        }
    }

private slots:
    void initTestCase() {
        view.rootContext()->setContextProperty("inputContext", &ctx);
        view.rootContext()->setContextProperty("clackpadDataDir", QStringLiteral(CLACKPAD_TEST_DATA_DIR));
        view.setSource(QUrl::fromLocalFile(QStringLiteral(CLACKPAD_TEST_QML_DIR "/KeyboardView.qml")));
        QVERIFY2(view.status() == QQuickView::Ready, "KeyboardView.qml failed to load");
        root = view.rootObject();
        QVERIFY(root);
        QVERIFY2(root->property("typingEngine").isValid() && !root->property("typingEngine").isNull(),
                 "typing engine not built: dictionary/casing/typo data did not load");
    }
    void init() { ctx.doc.clear(); ctx.returns = 0; QMetaObject::invokeMethod(root, "onHostContentChanged"); }

    void contractionFixAtBoundary() {
        typeText("cant ");
        QCOMPARE(ctx.doc, QStringLiteral("can’t "));
    }
    void typoMapFix() {
        typeText("teh ");
        QCOMPARE(ctx.doc, QStringLiteral("the "));
    }
    void curatedTypoMapIsLoaded() {
        typeText("actaully ");
        QCOMPARE(ctx.doc, QStringLiteral("actually "));
    }
    void realWordIsLeftAlone() {
        typeText("hello ");
        QCOMPARE(ctx.doc, QStringLiteral("hello "));
    }
    void backspaceDeletes() {
        typeText("hel");
        QVERIFY(QMetaObject::invokeMethod(root, "onBackspaceTapped"));
        QCOMPARE(ctx.doc, QStringLiteral("he"));
    }
    void returnIsARealKeyEventNotText() {
        typeText("ok");
        QVERIFY(QMetaObject::invokeMethod(root, "onReturnTapped"));
        QCOMPARE(ctx.returns, 1);
        QVERIFY(!ctx.doc.contains('\n'));
    }
    void numericFieldSwitchesLayer() {
        call("applyKeyboardType", 1);
        QCOMPARE(root->property("activeLayer").toString(), QStringLiteral("numeric"));
        call("applyKeyboardType", 0);
        QCOMPARE(root->property("activeLayer").toString(), QStringLiteral("letters"));
    }
};

QTEST_MAIN(QmlSmoke)
#include "qml_smoke.moc"
