#include "ClackpadPlugin.h"

#include "BoardArt.h"

#include <maliit/namespace.h>
#include <maliit/plugins/abstractinputmethodhost.h>

#include <QDir>
#include <QGuiApplication>
#include <QKeyEvent>
#include <QQmlContext>
#include <QQmlEngine>
#include <QQuickItem>
#include <QScreen>
#include <QStandardPaths>
#include <QUrl>

#ifndef CLACKPAD_PLUGIN_SHARE_DIR
#define CLACKPAD_PLUGIN_SHARE_DIR "/usr/share/clackpad"
#endif

namespace {

/// Where the QML and the word lists are. The environment variable is for tests and for a copy kept in $HOME.
QString shareDir()
{
    const QByteArray dir = qgetenv("CLACKPAD_SHARE_DIR");
    return dir.isEmpty() ? QStringLiteral(CLACKPAD_PLUGIN_SHARE_DIR) : QString::fromLocal8Bit(dir);
}

} // namespace

// ---- MaliitTarget ------------------------------------------------------------------------------------

void MaliitTarget::press(int key, const QString &text)
{
    m_host->sendKeyEvent(QKeyEvent(QEvent::KeyPress, key, Qt::NoModifier, text));
    m_host->sendKeyEvent(QKeyEvent(QEvent::KeyRelease, key, Qt::NoModifier, text));
}

void MaliitTarget::insertText(const QString &text) { m_host->sendCommitString(text); }

void MaliitTarget::deleteBackward(int count)
{
    for (int i = 0; i < count; ++i) press(Qt::Key_Backspace);
}

void MaliitTarget::pressReturn() { press(Qt::Key_Return, QStringLiteral("\r")); }

void MaliitTarget::moveCaret(int steps)
{
    for (int i = 0; i < qAbs(steps); ++i) press(steps < 0 ? Qt::Key_Left : Qt::Key_Right);
}

bool MaliitTarget::textBefore(QString &text)
{
    QString all;
    int cursor = 0;
    if (!m_host->surroundingText(all, cursor) || cursor < 0 || cursor > all.size()) return false;
    text = all.left(cursor);
    return true;
}

// ---- ClackpadInputMethod -----------------------------------------------------------------------------

ClackpadInputMethod::ClackpadInputMethod(MAbstractInputMethodHost *host) : MAbstractInputMethod(host), m_host(host), m_target(host) {}

ClackpadInputMethod::~ClackpadInputMethod() = default;

void ClackpadInputMethod::ensureViewCreated()
{
    if (m_view) return;
    // The Clackpad app's own folder: settings, words and snippets are shared with it.
    const QDir config(QStandardPaths::writableLocation(QStandardPaths::GenericConfigLocation));
    m_user.reset(new UserData(config.filePath(QStringLiteral("clackpad.mdhv"))));
    m_engine.reset(new KeyboardEngine(&m_target, shareDir() + QStringLiteral("/data"), m_user.data()));
    registerBoardArt();
    m_view.reset(new QQuickView());
    m_view->setFlags(Qt::FramelessWindowHint | Qt::WindowDoesNotAcceptFocus);
    m_view->setResizeMode(QQuickView::SizeRootObjectToView);
    m_view->rootContext()->setContextProperty(QStringLiteral("clackpadEngine"), m_engine.data());
    m_view->rootContext()->setContextProperty(QStringLiteral("clackpadUser"), m_user.data());
    m_view->setSource(QUrl::fromLocalFile(shareDir() + QStringLiteral("/qml/KeyboardView.qml")));
    const auto refit = [this] {
        const QSize was = m_view->size();
        fitToScreen();
        if (m_view->isVisible() && m_view->size() != was) publishArea();
    };
    fitToScreen();
    if (QScreen *screen = QGuiApplication::primaryScreen()) connect(screen, &QScreen::geometryChanged, this, refit);
    connect(m_user.data(), &UserData::settingsChanged, this, refit); // the key height
    // Maliit wants every window registered before it is created or shown.
    m_host->registerWindow(m_view.data(), Maliit::PositionCenterBottom);
}

/// The full width of the screen, and a height that leaves room for the text in either orientation.
void ClackpadInputMethod::fitToScreen()
{
    const QScreen *screen = QGuiApplication::primaryScreen();
    const QSize size = screen ? screen->size() : QSize(720, 1280);
    const qreal height = size.height() >= size.width() ? qMin(size.height() * 0.38, size.width() * 0.75) : size.height() * 0.5;
    m_view->resize(size.width(), qRound(height * m_user->keyHeight() / 100));
}

void ClackpadInputMethod::publishArea()
{
    const QRegion area(QRect(QPoint(0, 0), m_view->size()));
    m_host->setScreenRegion(area, m_view.data());
    m_host->setInputMethodArea(area, m_view.data());
}

void ClackpadInputMethod::show()
{
    const bool first = m_view.isNull();
    ensureViewCreated();
    if (first) startField();
    m_view->show();
    m_engine->wake();
    publishArea();
}

void ClackpadInputMethod::hide()
{
    if (!m_view) return;
    m_engine->rest();
    m_view->hide();
    m_host->setScreenRegion(QRegion(), m_view.data());
    m_host->setInputMethodArea(QRegion(), m_view.data());
}

/// Reads what the focused field asked for; true when it differs from the field being typed into.
bool ClackpadInputMethod::fieldChanged(KeyboardEngine::FieldKind &kind, ckp::FieldTraits &traits) const
{
    bool valid = false;
    const int type = m_host->contentType(valid);
    kind = KeyboardEngine::TextField;
    if (valid && type == Maliit::NumberContentType) kind = KeyboardEngine::NumberField;
    else if (valid && type == Maliit::PhoneNumberContentType) kind = KeyboardEngine::PhoneField;
    else if (valid && type == Maliit::EmailContentType) kind = KeyboardEngine::EmailField;
    else if (valid && type == Maliit::UrlContentType) kind = KeyboardEngine::UrlField;
    traits = ckp::FieldTraits();
    traits.literal = kind == KeyboardEngine::EmailField || kind == KeyboardEngine::UrlField;
    const bool hidden = m_host->hiddenText(valid);
    traits.hidden = valid && hidden;
    const bool capitals = m_host->autoCapitalizationEnabled(valid);
    traits.autoCapitals = !valid || capitals;
    const bool corrections = m_host->correctionEnabled(valid);
    traits.corrections = !valid || corrections;
    const bool predictions = m_host->predictionEnabled(valid);
    traits.predictions = !valid || predictions;
    return kind != m_kind || traits.hidden != m_traits.hidden || traits.autoCapitals != m_traits.autoCapitals ||
           traits.corrections != m_traits.corrections || traits.predictions != m_traits.predictions;
}

void ClackpadInputMethod::startField()
{
    if (!m_engine) return;
    fieldChanged(m_kind, m_traits);
    m_engine->startField(m_kind, m_traits);
}

void ClackpadInputMethod::update()
{
    if (!m_engine) return;
    // update() also follows every key we send, so the board is only set up again for a different kind of field.
    KeyboardEngine::FieldKind kind;
    ckp::FieldTraits traits;
    if (fieldChanged(kind, traits)) startField();
    else m_engine->hostChanged();
}

void ClackpadInputMethod::reset()
{
    if (m_engine) m_engine->hostChanged();
}

void ClackpadInputMethod::handleFocusChange(bool focusIn)
{
    if (focusIn) startField();
}

void ClackpadInputMethod::handleClientChange() { startField(); }

// ---- ClackpadPlugin ----------------------------------------------------------------------------------

QString ClackpadPlugin::name() const { return QStringLiteral("Clackpad"); }

MAbstractInputMethod *ClackpadPlugin::createInputMethod(MAbstractInputMethodHost *host) { return new ClackpadInputMethod(host); }

QSet<Maliit::HandlerState> ClackpadPlugin::supportedStates() const { return {Maliit::OnScreen}; }
