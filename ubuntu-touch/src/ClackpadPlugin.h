#pragma once

#include "KeyboardEngine.h"

#include <maliit/plugins/abstractinputmethod.h>
#include <maliit/plugins/inputmethodplugin.h>

#include <QObject>
#include <QQuickView>
#include <QScopedPointer>

/// Sends the engine's edits to the focused application through Maliit.
class MaliitTarget : public KeyboardHost {
public:
    explicit MaliitTarget(MAbstractInputMethodHost *host) : m_host(host) {}
    void insertText(const QString &text) override;
    void deleteBackward(int count) override;
    void pressReturn() override;
    void moveCaret(int steps) override;
    bool textBefore(QString &text) override;

private:
    void press(int key, const QString &text = QString());

    MAbstractInputMethodHost *m_host;
};

/// The input method maliit-server drives. Owns the window with KeyboardView.qml and its engine.
class ClackpadInputMethod : public MAbstractInputMethod {
    Q_OBJECT
public:
    explicit ClackpadInputMethod(MAbstractInputMethodHost *host);
    ~ClackpadInputMethod() override;

    void show() override;
    void hide() override;
    void update() override;
    void reset() override;
    void handleFocusChange(bool focusIn) override;
    void handleClientChange() override;

    QQuickView *view() const { return m_view.data(); }

private:
    void ensureViewCreated();
    void fitToScreen();
    void publishArea();
    void startField();
    bool fieldChanged(KeyboardEngine::FieldKind &kind, ckp::FieldTraits &traits) const;

    MAbstractInputMethodHost *m_host;
    MaliitTarget m_target;
    QScopedPointer<UserData> m_user; // in this order: the QML goes first, then what it talks to
    QScopedPointer<KeyboardEngine> m_engine;
    QScopedPointer<QQuickView> m_view;
    KeyboardEngine::FieldKind m_kind = KeyboardEngine::TextField;
    ckp::FieldTraits m_traits;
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
