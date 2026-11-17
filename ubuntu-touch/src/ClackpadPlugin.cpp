#include "ClackpadPlugin.h"
#include "InputContextBridge.h"

#include <maliit/plugins/abstractinputmethodhost.h>

#include <QQmlContext>
#include <QQuickItem>
#include <QQmlEngine>
#include <maliit/namespace.h>
#include <QUrl>

#ifndef CLACKPAD_QML_DIR
#define CLACKPAD_QML_DIR "/usr/share/clackpad/qml"
#endif
#ifndef CLACKPAD_DATA_DIR
#define CLACKPAD_DATA_DIR "/usr/share/clackpad/data"
#endif

ClackpadInputMethod::ClackpadInputMethod(MAbstractInputMethodHost *host)
    : MAbstractInputMethod(host), m_host(host)
{
}

ClackpadInputMethod::~ClackpadInputMethod() = default;

void ClackpadInputMethod::ensureViewCreated()
{
    if (!m_view.isNull()) return;

    m_view.reset(new QQuickView());
    m_bridge.reset(new InputContextBridge(m_host));

    QQmlContext *ctx = m_view->rootContext();
    ctx->setContextProperty("inputContext", m_bridge.data());
    // Baked-in install path for the bundled dictionary/casing-table data —
    // see CMakeLists.txt (CLACKPAD_DATA_DIR) and manifest.json.in.
    ctx->setContextProperty("clackpadDataDir", QStringLiteral(CLACKPAD_DATA_DIR));

    m_view->setSource(QUrl::fromLocalFile(QStringLiteral(CLACKPAD_QML_DIR "/KeyboardView.qml")));
    m_view->setResizeMode(QQuickView::SizeRootObjectToView);
    // Per maliit docs: register every plugin window BEFORE it is created/shown.
    m_host->registerWindow(m_view.data(), Maliit::PositionCenterBottom);
}

void ClackpadInputMethod::publishArea()
{
    if (m_view.isNull()) return;
    const QRegion r(QRect(QPoint(0, 0), m_view->size()));
    m_host->setScreenRegion(r, m_view.data());
    m_host->setInputMethodArea(r, m_view.data());
}

void ClackpadInputMethod::show()
{
    ensureViewCreated();
    m_view->show();
    publishArea();
}

void ClackpadInputMethod::hide()
{
    if (!m_view.isNull()) {
        m_view->hide();
        m_host->setScreenRegion(QRegion(), m_view.data());
        m_host->setInputMethodArea(QRegion(), m_view.data());
    }
}

void ClackpadInputMethod::handleClientChange()
{
    // The focused client changed: any in-progress word belongs to another field.
    if (m_view.isNull() || !m_view->rootObject()) return;
    QMetaObject::invokeMethod(m_view->rootObject(), "onHostContentChanged");
}

void ClackpadInputMethod::setState(const QSet<Maliit::HandlerState> &state)
{
    Q_UNUSED(state);
    // Core typing doesn't distinguish OnScreen/Hardware/Accessory handler
    // states — everything renders the same QML surface. A future feature
    // that needs to (e.g. hiding the suggestion bar for a hardware keyboard's
    // accessory bar) branches here.
}

void ClackpadInputMethod::update()
{
    if (m_view.isNull() || !m_view->rootObject() || !m_host) return;
    // ContentType is the documented way maliit-server reports the focused
    // field's input type (Number/PhoneNumber/...) — see
    // <maliit/plugins/abstractinputmethodhost.h>. Mapped to the same
    // 0/1/2 convention KeyboardView.qml's applyKeyboardType() expects.
    int type = 0;
    bool valid = false;
    const int ct = m_host->contentType(valid);
    switch (valid ? ct : Maliit::FreeTextContentType) {
    case Maliit::NumberContentType: type = 1; break;
    case Maliit::PhoneNumberContentType: type = 2; break;
    default: type = 0; break;
    }
    QMetaObject::invokeMethod(m_view->rootObject(), "applyKeyboardType", Q_ARG(QVariant, type));

    // caret-move-corruption fix (see KeyboardView.qml's onHostContentChanged
    // doc): update() is Maliit's general "input context state changed"
    // notification; forwarding it here lets the QML side reset its
    // in-progress word tracking on a genuine external change (e.g. the host
    // app's own caret move) while ignoring changes this view caused itself.
    QMetaObject::invokeMethod(m_view->rootObject(), "onHostContentChanged");
}

QString ClackpadPlugin::name() const
{
    return QStringLiteral("Clackpad");
}

MAbstractInputMethod *ClackpadPlugin::createInputMethod(MAbstractInputMethodHost *host)
{
    return new ClackpadInputMethod(host);
}

QSet<Maliit::HandlerState> ClackpadPlugin::supportedStates() const
{
    return { Maliit::OnScreen };
}
