#include "UserData.h"

#include "Snippets.h"

#include <QDateTime>
#include <QDir>
#include <QFileInfo>
#include <QJsonArray>
#include <QJsonDocument>
#include <QJsonObject>
#include <QSaveFile>
#include <QSettings>

namespace {

const int RECENT_EMOJI = 30;
const char *const INI = "keyboard.ini", *const WORDS = "learned_words.json", *const SNIPPETS = "snippets.txt", *const CLIPS = "clips.json";

ckp::U16 u16(const QString &s) { return s.toStdU16String(); }
QString qs(const ckp::U16 &s) { return QString::fromStdU16String(s); }

UserData::Words counts(const QJsonObject &o)
{
    UserData::Words out;
    for (auto it = o.begin(); it != o.end(); ++it) out.emplace_back(it.key().toStdString(), it.value().toInt());
    return out;
}

QJsonObject object(const UserData::Words &words)
{
    QJsonObject o;
    for (const auto &w : words) o.insert(QString::fromStdString(w.first), w.second);
    return o;
}

} // namespace

UserData::UserData(const QString &folder, QObject *parent) : QObject(parent), m_folder(folder)
{
    if (!m_folder.isEmpty()) load();
}

QByteArray UserData::readFile(const char *name) const
{
    QFile f(path(name));
    return f.open(QIODevice::ReadOnly) ? f.readAll() : QByteArray();
}

void UserData::writeFile(const char *name, const QByteArray &bytes)
{
    if (m_folder.isEmpty()) return;
    QDir().mkpath(m_folder);
    QSaveFile f(path(name));
    if (f.open(QIODevice::WriteOnly)) {
        f.setPermissions(QFile::ReadOwner | QFile::WriteOwner);
        f.write(bytes);
        f.commit();
    }
    m_stamp = stamp();
}

void UserData::write(const char *key, const QVariant &value)
{
    if (m_folder.isEmpty()) return;
    QDir().mkpath(m_folder);
    {
        QSettings s(path(INI), QSettings::IniFormat);
        s.setValue(QLatin1String(key), value);
    }
    m_stamp = stamp();
}

QString UserData::stamp() const
{
    QString out;
    for (const char *const name : {INI, WORDS, SNIPPETS, CLIPS}) {
        const QFileInfo f(path(name));
        out += QStringLiteral("%1:%2 ").arg(f.exists() ? f.lastModified().toMSecsSinceEpoch() : 0).arg(f.size());
    }
    return out;
}

void UserData::reload()
{
    if (!m_folder.isEmpty() && stamp() != m_stamp) load();
    if (m_clips.purge(QDateTime::currentMSecsSinceEpoch())) storeClips();
}

void UserData::load()
{
    {
        const QSettings s(path(INI), QSettings::IniFormat);
        m_corrections = s.value(QStringLiteral("corrections"), true).toBool();
        m_suggestions = s.value(QStringLiteral("suggestions"), true).toBool();
        m_learning = s.value(QStringLiteral("learning"), true).toBool();
        m_vibrate = s.value(QStringLiteral("vibrate"), false).toBool();
        m_keepClips = s.value(QStringLiteral("keepClips"), false).toBool();
        m_keyHeight = qBound(70, s.value(QStringLiteral("keyHeight"), 100).toInt(), 140);
        m_look = s.value(QStringLiteral("look"), QStringLiteral("classic")).toString();
        m_recentEmoji = s.value(QStringLiteral("recentEmoji")).toStringList().mid(0, RECENT_EMOJI);
        m_never.clear();
        for (const QString &w : s.value(QStringLiteral("neverCorrect")).toStringList()) m_never.insert(w.toStdString());
    }
    const QJsonObject learned = QJsonDocument::fromJson(readFile(WORDS)).object();
    m_words = counts(learned.value(QStringLiteral("en")).toObject());
    m_pairs = counts(learned.value(QStringLiteral("_pairs")).toObject().value(QStringLiteral("en")).toObject());
    m_snippets = QString::fromUtf8(readFile(SNIPPETS));

    const QJsonObject stored = QJsonDocument::fromJson(readFile(CLIPS)).object();
    std::vector<ckp::Clip> clips;
    for (const QJsonValue &v : stored.value(QStringLiteral("clips")).toArray()) {
        const QJsonObject o = v.toObject();
        ckp::Clip c;
        c.text = u16(o.value(QStringLiteral("text")).toString());
        c.at = qint64(o.value(QStringLiteral("at")).toDouble());
        c.sensitive = ckp::looksSensitive(c.text);
        c.pinned = o.value(QStringLiteral("pinned")).toBool();
        if (!c.text.empty()) clips.push_back(std::move(c));
    }
    m_clips.restore(std::move(clips));

    m_stamp = stamp();
    emit wordsLoaded();
    emit settingsChanged();
    emit recentEmojiChanged();
    emit snippetsChanged();
    emit clipsChanged();
}

void UserData::addRecentEmoji(const QString &emoji)
{
    if (m_recentEmoji.value(0) == emoji) return;
    m_recentEmoji.removeAll(emoji);
    m_recentEmoji.prepend(emoji);
    m_recentEmoji = m_recentEmoji.mid(0, RECENT_EMOJI);
    write("recentEmoji", m_recentEmoji);
    emit recentEmojiChanged();
}

// ---- snippets

QVariantList UserData::snippets() const
{
    QVariantList out;
    for (const auto &s : ckp::parseSnippets(u16(m_snippets)))
        out << QVariantMap{{QStringLiteral("key"), qs(s.key)}, {QStringLiteral("text"), qs(s.text)}};
    return out;
}

void UserData::storeSnippets(const QString &lines)
{
    m_snippets = lines;
    writeFile(SNIPPETS, lines.toUtf8());
    emit snippetsChanged();
}

bool UserData::saveSnippet(const QString &was, const QString &key, const QString &text)
{
    const ckp::Snippet wanted = ckp::cleanSnippet(u16(key), u16(text));
    if (wanted.key.empty()) return false;
    std::vector<ckp::Snippet> out;
    bool placed = false;
    for (const auto &s : ckp::parseSnippets(u16(m_snippets))) {
        if (s.key != u16(was) && s.key != wanted.key) out.push_back(s);
        else if (!placed) { out.push_back(wanted); placed = true; }
    }
    if (!placed) out.push_back(wanted);
    storeSnippets(qs(ckp::formatSnippets(out)));
    return true;
}

void UserData::removeSnippet(const QString &key)
{
    std::vector<ckp::Snippet> out;
    for (const auto &s : ckp::parseSnippets(u16(m_snippets)))
        if (s.key != u16(key)) out.push_back(s);
    storeSnippets(qs(ckp::formatSnippets(out)));
}

// ---- copied texts

void UserData::setKeepClips(bool on)
{
    if (m_keepClips == on) return;
    if (!on) {
        m_clips.clear();
        if (!m_folder.isEmpty()) QFile::remove(path(CLIPS));
        emit clipsChanged();
    }
    set(m_keepClips, on, "keepClips");
}

QVariantList UserData::clips() const
{
    QVariantList out;
    for (const bool pinned : {true, false})
        for (const auto &c : m_clips.clips())
            if (c.pinned == pinned)
                out << QVariantMap{{QStringLiteral("text"), qs(c.text)}, {QStringLiteral("sensitive"), c.sensitive}, {QStringLiteral("pinned"), c.pinned}};
    return out;
}

void UserData::storeClips()
{
    QJsonArray list;
    for (const auto &c : m_clips.clips())
        list << QJsonObject{{QStringLiteral("text"), qs(c.text)}, {QStringLiteral("at"), double(c.at)}, {QStringLiteral("pinned"), c.pinned}};
    writeFile(CLIPS, QJsonDocument(QJsonObject{{QStringLiteral("clips"), list}}).toJson(QJsonDocument::Compact));
    emit clipsChanged();
}

void UserData::seeClipboard(const QString &text)
{
    if (!m_keepClips || text.isEmpty() || text == m_lastClip) return;
    m_lastClip = text;
    const qint64 now = QDateTime::currentMSecsSinceEpoch();
    m_clips.purge(now);
    m_clips.record(u16(text), now);
    storeClips();
}

void UserData::pinClip(const QString &text, bool pinned)
{
    if (m_clips.pin(u16(text), pinned)) storeClips();
}

void UserData::removeClip(const QString &text)
{
    if (m_clips.remove(u16(text))) storeClips();
}

// ---- learned words

void UserData::storeWords(const Words &words, const Words &pairs, const std::unordered_set<std::string> &never)
{
    m_words = words;
    m_pairs = pairs;
    if (m_never != never) {
        m_never = never;
        QStringList list;
        for (const auto &w : never) list << QString::fromStdString(w);
        list.sort();
        write("neverCorrect", list);
    }
    const QJsonObject all{{QStringLiteral("en"), object(words)}, {QStringLiteral("_pairs"), QJsonObject{{QStringLiteral("en"), object(pairs)}}}};
    writeFile(WORDS, QJsonDocument(all).toJson(QJsonDocument::Compact));
}
