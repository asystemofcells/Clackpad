#include "Notes.h"

#include <QDir>
#include <QFile>
#include <QFileInfo>
#include <QLocale>
#include <QRegularExpression>
#include <QSaveFile>

#include <algorithm>

namespace {
const char *const OPEN = "open"; // holds the id of the page that was open last
const int TITLE = 80, PREVIEW = 120;
} // namespace

Notes::Notes(const QString &folder, QObject *parent) : QObject(parent), m_folder(folder)
{
    const QRegularExpression name(QStringLiteral("^\\d+\\.txt$"));
    for (const QFileInfo &f : QDir(folder).entryInfoList(QDir::Files)) {
        if (!name.match(f.fileName()).hasMatch()) continue;
        Note n;
        n.id = f.completeBaseName();
        n.when = f.lastModified();
        describe(n, read(n.id));
        m_notes << n;
    }
    sort();
    QFile last(m_folder + QLatin1Char('/') + QLatin1String(OPEN));
    const QString id = last.open(QIODevice::ReadOnly) ? QString::fromUtf8(last.readAll()) : QString();
    if (std::any_of(m_notes.begin(), m_notes.end(), [&id](const Note &n) { return n.id == id; })) open(id);
    else if (!m_notes.isEmpty()) open(m_notes[0].id);
    else create();
}

void Notes::describe(Note &note, const QString &text)
{
    // Only the start of a long page is looked at.
    const QStringList lines = text.left(2000).split(QLatin1Char('\n'));
    note.title.clear();
    note.preview.clear();
    for (const QString &raw : lines) {
        const QString line = raw.simplified();
        if (line.isEmpty()) continue;
        if (note.title.isEmpty()) note.title = line.left(TITLE);
        else note.preview += (note.preview.isEmpty() ? QString() : QStringLiteral(" ")) + line;
        if (note.preview.size() > PREVIEW) break;
    }
    note.preview = note.preview.left(PREVIEW);
}

void Notes::sort()
{
    std::stable_sort(m_notes.begin(), m_notes.end(), [](const Note &a, const Note &b) { return a.when > b.when; });
}

QString Notes::read(const QString &id) const
{
    QFile f(path(id));
    return f.open(QIODevice::ReadOnly) ? QString::fromUtf8(f.readAll()) : QString();
}

bool Notes::write(const QString &id, const QString &text) const
{
    QDir().mkpath(m_folder);
    QSaveFile out(path(id)); // written beside the old file and swapped in, so a crash cannot empty the page
    if (!out.open(QIODevice::WriteOnly)) return false;
    out.write(text.toUtf8());
    return out.commit();
}

QVariantList Notes::list() const
{
    const QLocale locale;
    const QDate today = QDate::currentDate();
    QVariantList out;
    for (const Note &n : m_notes) {
        const QString when = n.when.date() == today ? locale.toString(n.when.time(), QLocale::ShortFormat) : locale.toString(n.when.date(), QLocale::ShortFormat);
        out << QVariantMap{{QStringLiteral("id"), n.id}, {QStringLiteral("title"), n.title}, {QStringLiteral("preview"), n.preview}, {QStringLiteral("when"), when}};
    }
    return out;
}

void Notes::setCurrent(const QString &id, const QString &text)
{
    m_current = id;
    m_text = text;
    QFile last(m_folder + QLatin1Char('/') + QLatin1String(OPEN));
    if (last.open(QIODevice::WriteOnly)) last.write(id.toUtf8());
    emit changed();
}

void Notes::open(const QString &id) { setCurrent(id, read(id)); }

void Notes::create()
{
    qint64 id = QDateTime::currentMSecsSinceEpoch();
    while (QFile::exists(path(QString::number(id)))) ++id;
    setCurrent(QString::number(id), QString());
}

bool Notes::save(const QString &text)
{
    const auto at = std::find_if(m_notes.begin(), m_notes.end(), [this](const Note &n) { return n.id == m_current; });
    if (text.trimmed().isEmpty()) {
        m_text = text;
        if (at == m_notes.end()) return true;
        m_notes.erase(at);
        const bool gone = QFile::remove(path(m_current));
        emit changed();
        return gone;
    }
    if (at != m_notes.end() && text == m_text) return true;
    if (!write(m_current, text)) return false;
    m_text = text;
    Note n;
    n.id = m_current;
    n.when = QDateTime::currentDateTime();
    describe(n, text);
    if (at != m_notes.end()) m_notes.erase(at);
    m_notes.prepend(n);
    emit changed();
    return true;
}

void Notes::remove(const QString &id)
{
    const auto at = std::find_if(m_notes.begin(), m_notes.end(), [&id](const Note &n) { return n.id == id; });
    if (at == m_notes.end()) return;
    m_removedId = id;
    m_removedText = read(id);
    m_removedWhen = at->when;
    m_removedWasOpen = id == m_current;
    m_notes.erase(at);
    QFile::remove(path(id));
    if (!m_removedWasOpen) emit changed();
    else if (m_notes.isEmpty()) create();
    else open(m_notes[0].id);
}

void Notes::undoRemove()
{
    if (m_removedId.isEmpty() || !write(m_removedId, m_removedText)) return;
    QFile f(path(m_removedId));
    if (f.open(QIODevice::ReadWrite)) f.setFileTime(m_removedWhen, QFileDevice::FileModificationTime);
    Note n;
    n.id = m_removedId;
    n.when = m_removedWhen;
    describe(n, m_removedText);
    m_notes << n;
    sort();
    m_removedId.clear();
    if (m_removedWasOpen) open(n.id);
    else emit changed();
}
