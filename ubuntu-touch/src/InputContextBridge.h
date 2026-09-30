#pragma once

#include <QObject>

class MAbstractInputMethodHost;

/// QML-facing bridge exposed as the `inputContext` property on
/// KeyboardView.qml. Every method here forwards straight to the Maliit
/// `MAbstractInputMethodHost` the plugin was given by maliit-server — this
/// class has no state of its own beyond the host pointer.
///
/// NOTE (untested — see ubuntu-touch/README.md): the exact
/// MAbstractInputMethodHost method names/signatures below (sendCommitString,
/// sendKeyEvent for backspace) are written from the documented, stable
/// Maliit plugin API as of recent maliit-framework releases, but have not
/// been checked against real headers in this environment (no Maliit dev
/// packages were available to build against). Verify against
/// <maliit/abstractinputmethodhost.h> when building for real and adjust
/// this file if a signature has drifted.
class InputContextBridge : public QObject {
    Q_OBJECT
public:
    explicit InputContextBridge(MAbstractInputMethodHost *host, QObject *parent = nullptr);

    /// Commits `text` at the cursor, replacing any current preedit.
    Q_INVOKABLE void sendCommitString(const QString &text);

    /// Deletes `count` characters before the cursor by sending that many
    /// backspace key events — the simplest host-API-agnostic way to delete,
    /// since not every MAbstractInputMethodHost version exposes a direct
    /// "delete N chars" call.
    Q_INVOKABLE void deleteBackward(int count);

private:
    MAbstractInputMethodHost *m_host;
};
