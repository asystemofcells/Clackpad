#include "ClackpadPlugin.h"
#include "InputContextBridge.h"

#include <maliit/plugins/abstractinputmethodhost.h>

#include <QQmlContext>
#include <QQmlEngine>
#include <QUrl>

#ifndef CLACKPAD_QML_DIR
#define CLACKPAD_QML_DIR "/usr/share/clackpad/qml"
#endif
#ifndef CLACKPAD_DATA_DIR
#define CLACKPAD_DATA_DIR "/usr/share/clackpad/data"
#endif

ClackpadInputMethod::ClackpadInputMethod(MAbstractInputMethodHost *host, QWindow *window)
    : MAbstractInputMethod(host, window), m_host(host)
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
}

void ClackpadInputMethod::show()
{
    ensureViewCreated();
    m_view->show();
}

void ClackpadInputMethod::hide()
{
    if (!m_view.isNull()) m_view->hide();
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
    if (m_view.isNull() || !m_host) return;
    // ContentType is the documented way maliit-server reports the focused
    // field's input type (Number/PhoneNumber/...) — see
    // <maliit/plugins/abstractinputmethodhost.h>. Mapped to the same
    // 0/1/2 convention KeyboardView.qml's applyKeyboardType() expects.
    int type = 0;
    switch (m_host->contentType()) {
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

QStringList ClackpadPlugin::languages() const
{
    return { QStringLiteral("en_US") };
}

MAbstractInputMethod *ClackpadPlugin::createInputMethod(MAbstractInputMethodHost *host, QWindow *window)
{
    return new ClackpadInputMethod(host, window);
}
