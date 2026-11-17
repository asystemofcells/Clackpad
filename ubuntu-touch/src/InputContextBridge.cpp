#include "InputContextBridge.h"

#include <maliit/namespace.h>
#include <maliit/plugins/abstractinputmethodhost.h>

#include <QKeyEvent>

InputContextBridge::InputContextBridge(MAbstractInputMethodHost *host, QObject *parent)
    : QObject(parent), m_host(host)
{
}

void InputContextBridge::sendCommitString(const QString &text)
{
    if (!m_host || text.isEmpty()) return;
    m_host->sendCommitString(text);
}

void InputContextBridge::deleteBackward(int count)
{
    if (!m_host || count <= 0) return;
    for (int i = 0; i < count; ++i) {
        m_host->sendKeyEvent(QKeyEvent(QEvent::KeyPress, Qt::Key_Backspace, Qt::NoModifier));
        m_host->sendKeyEvent(QKeyEvent(QEvent::KeyRelease, Qt::Key_Backspace, Qt::NoModifier));
    }
}

void InputContextBridge::sendReturnKey()
{
    if (!m_host) return;
    m_host->sendKeyEvent(QKeyEvent(QEvent::KeyPress, Qt::Key_Return, Qt::NoModifier, QStringLiteral("\r")));
    m_host->sendKeyEvent(QKeyEvent(QEvent::KeyRelease, Qt::Key_Return, Qt::NoModifier, QStringLiteral("\r")));
}
