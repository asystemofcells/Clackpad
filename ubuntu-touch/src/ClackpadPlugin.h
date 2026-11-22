#pragma once

#include <maliit/plugins/abstractinputmethod.h>
#include <maliit/plugins/abstractinputmethodplugin.h>

#include <QScopedPointer>
#include <QQuickView>

class InputContextBridge;

/// The actual input method instance — one per active text field, created by
/// ClackpadPlugin. Owns the QQuickView hosting KeyboardView.qml and the
/// InputContextBridge that view talks back through.
///
/// NOTE (untested — see ubuntu-touch/README.md): written against the
/// documented MAbstractInputMethod virtual-method set from memory, without
/// Maliit dev headers available to compile against in this environment.
/// `show()`/`hide()`/`setState()` are the calls maliit-server is documented
/// to drive; double-check their exact signatures against
/// <maliit/plugins/abstractinputmethod.h> when building for real.
class ClackpadInputMethod : public MAbstractInputMethod {
    Q_OBJECT
public:
    explicit ClackpadInputMethod(MAbstractInputMethodHost *host, QWindow *window = nullptr);
    ~ClackpadInputMethod() override;

    void show() override;
    void hide() override;
    void setState(const QSet<Maliit::HandlerState> &state) override;

    /// Called by maliit-server when the focused field's content type changes
    /// (text/number/phone/...) — drives KeyboardView.qml's numeric-keypad
    /// switch (see KeyboardLayout.js's wantsNumericKeypad).
    void update() override;

private:
    void ensureViewCreated();

    MAbstractInputMethodHost *m_host;
    QScopedPointer<QQuickView> m_view;
    QScopedPointer<InputContextBridge> m_bridge;
};

/// The plugin entry point maliit-server discovers and loads. Its only job is
/// to hand out ClackpadInputMethod instances.
class ClackpadPlugin : public MAbstractInputMethodPlugin {
    Q_OBJECT
    Q_PLUGIN_METADATA(IID "org.maliit.plugins.inputmethod" FILE "clackpad-maliit-plugin.json")
    Q_INTERFACES(MAbstractInputMethodPlugin)

public:
    QString name() const override;
    QStringList languages() const override;
    MAbstractInputMethod *createInputMethod(MAbstractInputMethodHost *host, QWindow *window) override;
};
