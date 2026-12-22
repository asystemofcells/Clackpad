#include "PadHost.h"

#include <QClipboard>
#include <QDir>
#include <QFile>
#include <QFileInfo>
#include <QGuiApplication>
#include <QSaveFile>

PadHost::PadHost(const QString &file, QObject *parent) : QObject(parent), m_file(file)
{
    QFile in(file);
    if (in.open(QIODevice::ReadOnly)) m_saved = QString::fromUtf8(in.readAll());
}

bool PadHost::textBefore(QString &text)
{
    text = m_before;
    return true;
}

void PadHost::setBefore(const QString &text) { m_before = text; }

bool PadHost::save(const QString &text)
{
    QDir().mkpath(QFileInfo(m_file).absolutePath());
    QSaveFile out(m_file); // written beside the old file and swapped in, so a crash cannot empty the page
    if (!out.open(QIODevice::WriteOnly)) return false;
    out.write(text.toUtf8());
    return out.commit();
}

void PadHost::copy(const QString &text) { QGuiApplication::clipboard()->setText(text); }

QString PadHost::clipboard() const { return QGuiApplication::clipboard()->text(); }
