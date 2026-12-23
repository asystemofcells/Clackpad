#include "KeyboardEngine.h"

#include <QClipboard>
#include <QDate>
#include <QGuiApplication>
#include <QLocale>
#include <QMimeData>

#include <algorithm>
#include <chrono>

namespace {

const int STRIP_WORDS = 3;
const int ASKED_WORDS = 8; // as many as Android lists: its order depends on it
const int SYNC_DELAY_MS = 250;
const int STORE_DELAY_MS = 1200;

ckp::U16 u16(const QString &s) { return s.toStdU16String(); }
QString qs(const ckp::U16 &s) { return QString::fromStdU16String(s); }

} // namespace

KeyboardEngine::KeyboardEngine(KeyboardHost *host, const QString &dataDir, UserData *user, QObject *parent)
    : QObject(parent), m_host(host), m_user(user), m_engine(this)
{
    m_engine.fillIn = [](const ckp::U16 &text) {
        QString s = qs(text);
        const QLocale locale;
        s.replace(QStringLiteral("{date}"), locale.toString(QDate::currentDate(), QLocale::ShortFormat));
        s.replace(QStringLiteral("{time}"), locale.toString(QTime::currentTime(), QLocale::ShortFormat));
        if (s.contains(QStringLiteral("{clipboard}"))) s.replace(QStringLiteral("{clipboard}"), QGuiApplication::clipboard()->text());
        return u16(s);
    };
    m_keptClips = m_user->keepClips();
    m_vibrated = m_user->vibrate();
    takeWords();
    takeSettings();
    connect(m_user, &UserData::wordsLoaded, this, &KeyboardEngine::takeWords);
    connect(m_user, &UserData::settingsChanged, this, &KeyboardEngine::takeSettings);
    connect(m_user, &UserData::snippetsChanged, this, &KeyboardEngine::takeSettings);
    connect(QGuiApplication::clipboard(), &QClipboard::dataChanged, this, &KeyboardEngine::lookAtClipboard);
    connect(&m_haptics, &Haptics::refused, this, [this] {
        m_vibrationRefused = true;
        emit vibrationRefusedChanged();
        m_user->setVibrate(false);
    });

    const std::string dir = dataDir.toStdString();
    m_loading = std::async(std::launch::async, [dir] { return ckp::Lexicon::load(dir); });
    m_loadPoll.setInterval(30);
    connect(&m_loadPoll, &QTimer::timeout, this, &KeyboardEngine::takeLexicon);
    m_loadPoll.start();
    m_syncDelay.setSingleShot(true);
    m_syncDelay.setInterval(SYNC_DELAY_MS);
    connect(&m_syncDelay, &QTimer::timeout, this, &KeyboardEngine::syncNow);
    m_storeDelay.setSingleShot(true);
    m_storeDelay.setInterval(STORE_DELAY_MS);
    connect(&m_storeDelay, &QTimer::timeout, this, &KeyboardEngine::storeWords);
    connect(this, &KeyboardEngine::capsLockChanged, this, &KeyboardEngine::refresh);
}

KeyboardEngine::~KeyboardEngine()
{
    if (m_storeDelay.isActive()) storeWords();
}

void KeyboardEngine::takeLexicon()
{
    if (m_loading.wait_for(std::chrono::seconds(0)) != std::future_status::ready) return;
    m_loadPoll.stop();
    const auto lexicon = m_loading.get();
    if (!lexicon) {
        qWarning("Clackpad: the word list could not be read; typing without corrections or suggestions");
        return;
    }
    m_engine.setLexicon(lexicon);
    emit readyChanged();
    refresh();
}

// ---- settings and memory ------------------------------------------------------------------------------

void KeyboardEngine::takeSettings()
{
    m_engine.setHelp(m_user->corrections(), m_user->suggestions());
    if (m_engine.learned().enabled != m_user->learning()) m_engine.setLearning(m_user->learning());
    m_engine.setSnippets(ckp::parseSnippets(u16(m_user->snippetLines())));
    if (m_user->keepClips() && !m_keptClips) m_user->skipClipboard(QGuiApplication::clipboard()->text());
    m_keptClips = m_user->keepClips();
    if (m_user->vibrate() && !m_vibrated) {
        m_vibrationRefused = false;
        emit vibrationRefusedChanged();
        m_haptics.tap(); // felt at once, or refused at once
    }
    m_vibrated = m_user->vibrate();
    refresh();
}

void KeyboardEngine::takeWords()
{
    m_engine.setNeverCorrect(m_user->neverCorrect());
    m_engine.restoreLearned(m_user->words(), m_user->pairs());
    m_wordsVersion = m_engine.learned().version();
    m_never = m_engine.neverCorrect();
    m_storeDelay.stop();
    emit wordsChanged();
}

/// Stores the words a little after they changed, so that typing never waits for the disk.
void KeyboardEngine::noteWords()
{
    if (m_wordsVersion == m_engine.learned().version() && m_never == m_engine.neverCorrect()) return;
    m_wordsVersion = m_engine.learned().version();
    m_never = m_engine.neverCorrect();
    if (!m_storeDelay.isActive()) m_storeDelay.start();
    emit wordsChanged();
}

void KeyboardEngine::storeWords()
{
    m_storeDelay.stop();
    m_user->storeWords(m_engine.learned().words().entries(), m_engine.learned().pairs().entries(), m_engine.neverCorrect());
}

QVariantList KeyboardEngine::words() const
{
    UserData::Words all = m_engine.learned().words().entries();
    for (const auto &w : m_engine.neverCorrect())
        if (m_engine.learned().words().count(w) == 0) all.emplace_back(w, 0);
    std::sort(all.begin(), all.end(), [](const ckp::WordCounts::Entry &a, const ckp::WordCounts::Entry &b) {
        return a.second != b.second ? a.second > b.second : a.first < b.first;
    });
    QVariantList out;
    for (const auto &w : all) out << QVariantMap{{QStringLiteral("word"), QString::fromStdString(w.first)}, {QStringLiteral("count"), w.second}};
    return out;
}

void KeyboardEngine::forgetWord(const QString &word)
{
    m_engine.forgetWord(word.toStdString());
    noteWords();
    storeWords();
    refresh();
}

void KeyboardEngine::forgetAllWords()
{
    m_engine.forgetAllWords();
    noteWords();
    storeWords();
    refresh();
}

void KeyboardEngine::wake()
{
    m_awake = true;
    if (!m_storeDelay.isActive()) m_user->reload();
    lookAtClipboard();
}

void KeyboardEngine::rest()
{
    m_awake = false;
    if (m_storeDelay.isActive()) storeWords();
}

/// Ubuntu Touch gives the clipboard only to what is in front, so this asks when that is us. Never while a
/// password is typed, and never for a text its source marks as secret.
void KeyboardEngine::lookAtClipboard()
{
    if (!m_awake || m_hidden || !m_user->keepClips()) return;
    const QMimeData *const data = QGuiApplication::clipboard()->mimeData();
    if (!data || !data->hasText() || data->data(QStringLiteral("x-kde-passwordManagerHint")) == "secret") return;
    m_user->seeClipboard(data->text());
}

void KeyboardEngine::feel()
{
    if (m_user->vibrate()) m_haptics.tap();
}

// ---- the field ----------------------------------------------------------------------------------------

QString KeyboardEngine::undoWord() const { return qs(m_engine.undoWord()); }

void KeyboardEngine::startField(FieldKind kind, const ckp::FieldTraits &traits)
{
    m_syncDelay.stop();
    m_kind = kind;
    m_hidden = traits.hidden;
    m_engine.startField(traits);
    syncNow();
    emit fieldStarted();
}

void KeyboardEngine::startPlain()
{
    ckp::FieldTraits traits;
    traits.literal = true;
    startField(TextField, traits);
}

void KeyboardEngine::hostChanged() { m_syncDelay.start(); }

void KeyboardEngine::syncNow()
{
    QString before;
    // Without the text there is nothing to compare with, and dropping the word in progress on every signal
    // would switch corrections off for good, so what was typed stands.
    if (m_host->textBefore(before)) m_engine.syncContext(u16(before));
    refresh();
}

void KeyboardEngine::refresh()
{
    m_suggestions.clear();
    for (const auto &w : m_engine.suggestions(ASKED_WORDS, m_capsLock)) {
        if (m_suggestions.size() == STRIP_WORDS) break;
        m_suggestions << qs(w);
    }
    noteWords();
    emit changed();
}

void KeyboardEngine::edit(int deleteBefore, const ckp::U16 &text)
{
    if (deleteBefore > 0) m_host->deleteBackward(deleteBefore);
    if (!text.empty()) m_host->insertText(qs(text));
    if (m_syncDelay.isActive()) m_syncDelay.start();
}

void KeyboardEngine::stepBack(int steps)
{
    m_host->moveCaret(-steps);
    m_syncDelay.start();
}

void KeyboardEngine::typeText(const QString &text)
{
    m_engine.typeText(u16(text));
    refresh();
}

void KeyboardEngine::space()
{
    m_engine.space();
    refresh();
}

void KeyboardEngine::enter()
{
    m_engine.beforeReturn();
    // A real key press, not a line feed in the text: chat and search fields act on the key.
    m_host->pressReturn();
    refresh();
}

void KeyboardEngine::backspace()
{
    m_engine.backspace();
    refresh();
}

void KeyboardEngine::pick(const QString &word)
{
    m_engine.pick(u16(word));
    refresh();
}

void KeyboardEngine::undoCorrection()
{
    m_engine.undoCorrection();
    refresh();
}

void KeyboardEngine::putEmoji(const QString &emoji)
{
    m_engine.insert(u16(emoji));
    if (!m_hidden) m_user->addRecentEmoji(emoji);
    refresh();
}

void KeyboardEngine::putText(const QString &text)
{
    m_engine.insert(u16(text));
    refresh();
}

void KeyboardEngine::putSnippet(const QString &text)
{
    m_engine.insertSnippet(u16(text));
    refresh();
}

void KeyboardEngine::moveCaret(int steps)
{
    if (steps == 0) return;
    m_engine.forgetContext();
    m_host->moveCaret(steps);
    m_syncDelay.start();
    refresh();
}

bool KeyboardEngine::glide(const QVariantList &points, const QVariantMap &centers, qreal keyWidth, bool capital)
{
    std::vector<ckp::Point> path;
    path.reserve(size_t(points.size() / 2));
    for (int i = 0; i + 1 < points.size(); i += 2) path.push_back(ckp::Point{points[i].toDouble(), points[i + 1].toDouble()});
    ckp::KeyCenters keys;
    for (auto it = centers.begin(); it != centers.end(); ++it) {
        const QVariantList at = it.value().toList();
        if (it.key().size() == 1 && at.size() == 2) keys.emplace_back(it.key()[0].toLatin1(), ckp::Point{at[0].toDouble(), at[1].toDouble()});
    }
    const bool found = m_engine.glide(path, keys, keyWidth, capital, m_capsLock);
    refresh();
    return found;
}
