// The buzz of a key press against a pretend com.lomiri.hfd. CTest runs this on a bus of its own, which stands
// in for the system bus.
#include "KeyboardEngine.h"

#include <QDBusConnection>
#include <QDBusError>
#include <QDBusInterface>
#include <QtTest>

class Vibrator : public QObject {
    Q_OBJECT
    Q_CLASSINFO("D-Bus Interface", "com.lomiri.hfd.Vibrator")
public:
    QVector<int> buzzes;
public slots:
    void vibrate(int ms) { buzzes << ms; }
};

class NoHost : public KeyboardHost {
public:
    void insertText(const QString &) override {}
    void deleteBackward(int) override {}
    void pressReturn() override {}
    void moveCaret(int) override {}
    bool textBefore(QString &) override { return false; }
};

class HapticsTest : public QObject {
    Q_OBJECT
private slots:
    void buzzesOnlyWhenWantedAndGivesUpWhenRefused()
    {
        if (qgetenv("DBUS_SYSTEM_BUS_ADDRESS").isEmpty()) QSKIP("needs a bus of its own: dbus-run-session");
        NoHost host;
        UserData user;
        KeyboardEngine engine(&host, QStringLiteral("/nonexistent"), &user);

        // Nobody answers: the switch goes back by itself and the settings say why.
        user.setVibrate(true);
        QTRY_VERIFY(engine.vibrationRefused());
        QVERIFY(!user.vibrate());

        // On its own thread's connection the service is another program, as on a phone.
        QDBusConnection service = QDBusConnection::connectToBus(QString::fromLocal8Bit(qgetenv("DBUS_SYSTEM_BUS_ADDRESS")), "service");
        Vibrator vibrator;
        QVERIFY(service.registerObject("/com/lomiri/hfd", &vibrator, QDBusConnection::ExportAllSlots));
        QVERIFY(service.registerService("com.lomiri.hfd"));

        engine.feel();
        QTest::qWait(100);
        QVERIFY(vibrator.buzzes.isEmpty()); // still off
        user.setVibrate(true);
        QTRY_COMPARE(vibrator.buzzes.size(), 1); // felt when it is switched on
        engine.feel();
        QTRY_COMPARE(vibrator.buzzes.size(), 2);
        QCOMPARE(vibrator.buzzes[1], Haptics::KEY_MS + 0);
        QTest::qWait(100);
        QVERIFY(user.vibrate() && !engine.vibrationRefused());
    }
};

QTEST_MAIN(HapticsTest)
#include "haptics_test.moc"
