#include "PadHost.h"

#include <QClipboard>
#include <QDir>
#include <QGuiApplication>
#include <QRegularExpression>
#include <QSaveFile>
#include <QTextBoundaryFinder>

bool PadHost::textBefore(QString &text)
{
    text = m_before;
    return true;
}

void PadHost::setBefore(const QString &text) { m_before = text; }

int PadHost::step(const QString &text, int at, int by) const
{
    QTextBoundaryFinder finder(QTextBoundaryFinder::Grapheme, text);
    finder.setPosition(at);
    const int next = by < 0 ? finder.toPreviousBoundary() : finder.toNextBoundary();
    return next < 0 ? at : next;
}

void PadHost::copy(const QString &text) { QGuiApplication::clipboard()->setText(text); }

QString PadHost::clipboard() const { return QGuiApplication::clipboard()->text(); }

QUrl PadHost::exportFile(const QString &text) const
{
    QString name = text.trimmed().section(QLatin1Char('\n'), 0, 0).left(40);
    name = name.replace(QRegularExpression(QStringLiteral("[^\\w -]+"), QRegularExpression::UseUnicodePropertiesOption), QString()).simplified();
    if (name.isEmpty()) name = QStringLiteral("Clackpad");
    QDir(m_exports).removeRecursively(); // the last one has been taken by now
    QDir().mkpath(m_exports);
    const QString path = QDir(m_exports).filePath(name + QStringLiteral(".txt"));
    QSaveFile out(path);
    if (!out.open(QIODevice::WriteOnly)) return QUrl();
    out.write(text.toUtf8());
    return out.commit() ? QUrl::fromLocalFile(path) : QUrl();
}
