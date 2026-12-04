#pragma once

#include <maliit/plugins/abstractinputmethod.h>
#include <maliit/plugins/inputmethodplugin.h>

#include <QObject>
#include <QScopedPointer>
#include <QQuickView>

class InputContextBridge;

/// The input method instance maliit-server drives. Owns the QQuickView hosting
/// KeyboardView.qml and the InputContextBridge that view talks back through.
///
/// EVIDENCE: this compiles against the REAL maliit-framework-dev 2.3.0 headers
/// (Ubuntu 24.04 apt) with Qt 5.15 (BUILT-HERE, see ubuntu-touch/README.md). That
/// proves the API shape only. Whether Lomiri's maliit-server loads a plugin that
/// arrives through a click is NOT established (NEEDS-DEVICE-VALIDATION).
class ClackpadInputMethod : public MAbstractInputMethod {
    Q_OBJECT
public:
    explicit ClackpadInputMethod(MAbstractInputMethodHost *host);
    ~ClackpadInputMethod() override;

    void show() override;
    void hide() override;
    void setState(const QSet<Maliit::HandlerState> &state) override;
    void update() override;
    void handleClientChange() override;

private:
    void ensureViewCreated();
    void publishArea();

    MAbstractInputMethodHost *m_host;
    QScopedPointer<QQuickView> m_view;
    QScopedPointer<InputContextBridge> m_bridge;
};

/// Plugin entry point maliit-server discovers (Maliit::Plugins::InputMethodPlugin 1.1).
class ClackpadPlugin : public QObject, public Maliit::Plugins::InputMethodPlugin {
    Q_OBJECT
    Q_PLUGIN_METADATA(IID "org.maliit.plugins.InputMethodPlugin/1.1" FILE "clackpad-maliit-plugin.json")
    Q_INTERFACES(Maliit::Plugins::InputMethodPlugin)

public:
    QString name() const override;
    MAbstractInputMethod *createInputMethod(MAbstractInputMethodHost *host) override;
    QSet<Maliit::HandlerState> supportedStates() const override;
};
