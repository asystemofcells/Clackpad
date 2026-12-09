// Loads the built plugin .so with QPluginLoader, as maliit-server would, and checks
// it exposes the Maliit InputMethodPlugin interface. Does not create an input method
// (that needs a live maliit-server host) and says nothing about Lomiri accepting it.
#include <QCoreApplication>
#include <QPluginLoader>
#include <QtTest>
#include <maliit/plugins/inputmethodplugin.h>

class PluginLoad : public QObject {
    Q_OBJECT
private slots:
    void loadsAndImplementsInterface() {
        QPluginLoader l(QStringLiteral(CLACKPAD_PLUGIN_PATH));
        QVERIFY2(l.load(), qPrintable(l.errorString()));
        QCOMPARE(l.metaData().value("IID").toString(),
                 QStringLiteral("org.maliit.plugins.InputMethodPlugin/1.1"));
        auto *p = qobject_cast<Maliit::Plugins::InputMethodPlugin *>(l.instance());
        QVERIFY(p);
        QCOMPARE(p->name(), QStringLiteral("Clackpad"));
        QVERIFY(p->supportedStates().contains(Maliit::OnScreen));
    }
};
QTEST_MAIN(PluginLoad)
#include "plugin_load.moc"
