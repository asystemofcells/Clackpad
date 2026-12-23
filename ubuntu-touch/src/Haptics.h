#pragma once

#include <QObject>

/// A short buzz through com.lomiri.hfd, the vibration service of Ubuntu Touch. Its confinement lets every
/// app call it (apparmor-easyprof-ubuntu, templates/ubuntu/20.04/ubuntu-sdk). Whether the phone has a motor
/// and the user allows it is only known from the answer.
class Haptics : public QObject {
    Q_OBJECT
public:
    using QObject::QObject;

    static const int KEY_MS = 12;

    void tap(int ms = KEY_MS);

signals:
    void refused();
};
