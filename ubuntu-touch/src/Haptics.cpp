#include "Haptics.h"

#include <QDBusConnection>
#include <QDBusMessage>
#include <QDBusPendingCallWatcher>
#include <QDBusPendingReply>

void Haptics::tap(int ms)
{
    QDBusMessage call = QDBusMessage::createMethodCall(QStringLiteral("com.lomiri.hfd"), QStringLiteral("/com/lomiri/hfd"),
                                                       QStringLiteral("com.lomiri.hfd.Vibrator"), QStringLiteral("vibrate"));
    call << ms;
    auto *answer = new QDBusPendingCallWatcher(QDBusConnection::systemBus().asyncCall(call), this);
    connect(answer, &QDBusPendingCallWatcher::finished, this, [this](QDBusPendingCallWatcher *w) {
        if (QDBusPendingReply<>(*w).isError()) emit refused();
        w->deleteLater();
    });
}
