#include "KeyboardEngine.h"

#include <QSettings>

#include <chrono>

namespace {

const int STRIP_WORDS = 3;
const int SYNC_DELAY_MS = 250;

ckp::U16 u16(const QString &s) { return s.toStdU16String(); }
QString qs(const ckp::U16 &s) { return QString::fromStdU16String(s); }

} // namespace

KeyboardEngine::KeyboardEngine(KeyboardHost *host, const QString &dataDir, const QString &settingsFile, QObject *parent)
    : QObject(parent), m_host(host), m_settingsFile(settingsFile), m_engine(this)
{
    loadNeverCorrect();
    const std::string dir = dataDir.toStdString();
    m_loading = std::async(std::launch::async, [dir] { return ckp::Lexicon::load(dir); });
    m_loadPoll.setInterval(30);
    connect(&m_loadPoll, &QTimer::timeout, this, &KeyboardEngine::takeLexicon);
    m_loadPoll.start();
    m_syncDelay.setSingleShot(true);
    m_syncDelay.setInterval(SYNC_DELAY_MS);
    connect(&m_syncDelay, &QTimer::timeout, this, &KeyboardEngine::syncNow);
    connect(this, &KeyboardEngine::capsLockChanged, this, &KeyboardEngine::refresh);
}

KeyboardEngine::~KeyboardEngine() = default;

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

void KeyboardEngine::loadNeverCorrect()
{
    if (m_settingsFile.isEmpty()) return;
    std::unordered_set<std::string> words;
    for (const QString &w : QSettings(m_settingsFile, QSettings::IniFormat).value(QStringLiteral("neverCorrect")).toStringList())
        words.insert(w.toStdString());
    m_savedWords = words.size();
    m_engine.setNeverCorrect(words);
}

void KeyboardEngine::saveNeverCorrect()
{
    const auto &words = m_engine.neverCorrect();
    if (m_settingsFile.isEmpty() || words.size() == m_savedWords) return;
    QStringList list;
    for (const auto &w : words) list << QString::fromStdString(w);
    list.sort();
    QSettings(m_settingsFile, QSettings::IniFormat).setValue(QStringLiteral("neverCorrect"), list);
    m_savedWords = words.size();
}

QString KeyboardEngine::undoWord() const { return qs(m_engine.undoWord()); }

void KeyboardEngine::startField(FieldKind kind, const ckp::FieldTraits &traits)
{
    m_syncDelay.stop();
    m_kind = kind;
    m_engine.startField(traits);
    syncNow();
    emit fieldStarted();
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
    for (const auto &w : m_engine.suggestions(STRIP_WORDS, m_capsLock)) {
        if (m_suggestions.size() == STRIP_WORDS) break;
        m_suggestions << qs(w);
    }
    emit changed();
}

void KeyboardEngine::edit(int deleteBefore, const ckp::U16 &text)
{
    if (deleteBefore > 0) m_host->deleteBackward(deleteBefore);
    if (!text.empty()) m_host->insertText(qs(text));
    if (m_syncDelay.isActive()) m_syncDelay.start();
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
    saveNeverCorrect();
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
    saveNeverCorrect();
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
