// The built plugin, loaded the way maliit-server loads it and given a pretend server: the window it
// registers, the area it claims, and what reaches the focused field. It says nothing about whether the
// maliit-server on a phone accepts it.
#include "KeyboardEngine.h"

#include <maliit/namespace.h>
#include <maliit/plugins/abstractinputmethod.h>
#include <maliit/plugins/abstractinputmethodhost.h>
#include <maliit/plugins/inputmethodplugin.h>
// The host interface returns a list of these; not every maliit-framework package installs its header.
#if __has_include(<maliit/plugins/plugindescription.h>)
#include <maliit/plugins/plugindescription.h>
#else
class MImPluginDescription {};
#endif

#include <QKeyEvent>
#include <QPluginLoader>
#include <QQmlContext>
#include <QQuickItem>
#include <QQuickView>
#include <QRegion>
#include <QtTest>

class FakeServer : public MAbstractInputMethodHost {
    Q_OBJECT
public:
    QString text;
    int type = Maliit::FreeTextContentType;
    bool hidden = false;
    int returns = 0;
    QWindow *window = nullptr;
    QRegion area;

    int contentType(bool &valid) override { valid = true; return type; }
    bool correctionEnabled(bool &valid) override { valid = false; return false; }
    bool predictionEnabled(bool &valid) override { valid = false; return false; }
    bool autoCapitalizationEnabled(bool &valid) override { valid = false; return false; }
    bool surroundingText(QString &t, int &cursor) override { t = text; cursor = text.size(); return true; }
    bool hasSelection(bool &valid) override { valid = false; return false; }
    int inputMethodMode(bool &valid) override { valid = false; return 0; }
    QRect preeditRectangle(bool &valid) override { valid = false; return QRect(); }
    QRect cursorRectangle(bool &valid) override { valid = false; return QRect(); }
    int anchorPosition(bool &valid) override { valid = false; return 0; }
    bool hiddenText(bool &valid) override { valid = true; return hidden; }
    QString selection(bool &valid) override { valid = false; return QString(); }
    void registerWindow(QWindow *w, Maliit::Position) override { window = w; }
    // Not in the older maliit-framework of Ubuntu Touch, so not marked as an override.
    virtual QVariant inputMethodQuery(Qt::InputMethodQuery, const QVariant &) const { return QVariant(); }

    void sendPreeditString(const QString &, const QList<Maliit::PreeditTextFormat> &, int, int, int) override {}
    void sendCommitString(const QString &s, int, int, int) override { text += s; }
    void sendKeyEvent(const QKeyEvent &e, Maliit::EventRequestType) override
    {
        if (e.type() != QEvent::KeyPress) return;
        if (e.key() == Qt::Key_Backspace) text.chop(1);
        if (e.key() == Qt::Key_Return) ++returns;
    }
    void notifyImInitiatedHiding() override {}
    void invokeAction(const QString &, const QKeySequence &) override {}
    void setRedirectKeys(bool) override {}
    void setDetectableAutoRepeat(bool) override {}
    void setGlobalCorrectionEnabled(bool) override {}
    void switchPlugin(Maliit::SwitchDirection) override {}
    void switchPlugin(const QString &) override {}
    void setScreenRegion(const QRegion &, QWindow *) override {}
    void setInputMethodArea(const QRegion &r, QWindow *) override { area = r; }
    void setSelection(int, int) override {}
    void setOrientationAngleLocked(bool) override {}
    QList<MImPluginDescription> pluginDescriptions(Maliit::HandlerState) const override { return {}; }
    Maliit::Plugins::AbstractPluginSetting *registerPluginSetting(const QString &, const QString &, Maliit::SettingEntryType,
                                                                  const QVariantMap &) override { return nullptr; }
};

class PluginTest : public QObject {
    Q_OBJECT
    QTemporaryDir home;

private slots:
    void initTestCase()
    {
        qputenv("XDG_CONFIG_HOME", home.path().toLocal8Bit());
        qputenv("CLACKPAD_SHARE_DIR", CLACKPAD_TEST_SHARE_DIR);
    }
    void typesThroughMaliit()
    {
        QPluginLoader loader(QStringLiteral(CLACKPAD_PLUGIN_PATH));
        QVERIFY2(loader.load(), qPrintable(loader.errorString()));
        QCOMPARE(loader.metaData().value("IID").toString(), QStringLiteral("org.maliit.plugins.InputMethodPlugin/1.1"));
        auto *plugin = qobject_cast<Maliit::Plugins::InputMethodPlugin *>(loader.instance());
        QVERIFY(plugin);
        QCOMPARE(plugin->name(), QStringLiteral("Clackpad"));
        QVERIFY(plugin->supportedStates().contains(Maliit::OnScreen));

        FakeServer server;
        QScopedPointer<MAbstractInputMethod> im(plugin->createInputMethod(&server));
        QVERIFY(im);
        im->update(); // before it was ever shown: nothing to do, nothing to crash
        im->show();
        auto *view = qobject_cast<QQuickView *>(server.window);
        QVERIFY(view);
        QCOMPARE(view->status(), QQuickView::Ready);
        QVERIFY(view->width() > 200 && view->height() > 100);
        QCOMPARE(server.area.boundingRect().size(), view->size());

        QObject *engine = view->rootContext()->contextProperty("clackpadEngine").value<QObject *>();
        QVERIFY(engine);
        QTRY_VERIFY_WITH_TIMEOUT(engine->property("ready").toBool(), 20000);
        const auto type = [&](const QString &s) {
            for (const QChar c : s) {
                if (c == ' ') QMetaObject::invokeMethod(engine, "space");
                else QMetaObject::invokeMethod(engine, "typeText", Q_ARG(QString, QString(c)));
                im->update(); // maliit reports every one of our edits back
            }
        };
        type("so teh cat");
        QCOMPARE(server.text, QStringLiteral("so the cat"));
        QMetaObject::invokeMethod(engine, "enter");
        QCOMPARE(server.returns, 1);

        // The symbols page stays up while the server reports our own typing.
        view->rootObject()->setProperty("page", "symbols1");
        type("1");
        QCOMPARE(view->rootObject()->property("page").toString(), QStringLiteral("symbols1"));

        server.text.clear();
        server.type = Maliit::NumberContentType;
        im->update();
        QCOMPARE(view->rootObject()->property("page").toString(), QStringLiteral("number"));

        server.type = Maliit::FreeTextContentType;
        server.hidden = true;
        im->handleClientChange();
        QCOMPARE(view->rootObject()->property("page").toString(), QStringLiteral("letters"));
        type("teh ");
        QCOMPARE(server.text, QStringLiteral("teh "));
        QVERIFY(engine->property("suggestions").toStringList().isEmpty());

        // The settings are the app's, and a taller board claims more of the screen.
        QObject *user = view->rootContext()->contextProperty("clackpadUser").value<QObject *>();
        QVERIFY(user);
        const int height = view->height();
        user->setProperty("keyHeight", 116);
        QVERIFY(view->height() > height);
        QCOMPARE(server.area.boundingRect().size(), view->size());
        QVERIFY(QFile::exists(home.filePath("clackpad.mdhv/keyboard.ini")));

        // What the app stored meanwhile holds when the keyboard comes up again. Learned words are stored on hiding.
        server.hidden = false;
        im->handleClientChange();
        type("zibblequonk zibblequonk zibblequonk ");
        im->hide();
        QVERIFY(server.area.isEmpty());
        QVERIFY(!view->isVisible());
        QFile words(home.filePath("clackpad.mdhv/learned_words.json"));
        QVERIFY(words.open(QIODevice::ReadOnly));
        QVERIFY(words.readAll().contains("\"zibblequonk\":3"));
        QFile snippets(home.filePath("clackpad.mdhv/snippets.txt"));
        QVERIFY(snippets.open(QIODevice::WriteOnly));
        snippets.write("brb=be right back\n");
        snippets.close();
        server.text.clear();
        im->show();
        im->handleClientChange();
        type("brb ");
        QCOMPARE(server.text, QStringLiteral("be right back "));

        im->hide();
        QVERIFY(server.area.isEmpty());
        QVERIFY(!view->isVisible());
    }
};

QTEST_MAIN(PluginTest)
#include "plugin_test.moc"
