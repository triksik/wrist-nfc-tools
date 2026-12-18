/*
 * Wrist NFC Tools for AsteroidOS.
 *
 * Same shape as the other AsteroidOS apps: the UI is QML
 * (main.qml), C++ registers the NfcBackend type (nfcd D-Bus
 * client + Type 4 card emulation, see ../../SPEC.md) and hands
 * over to AsteroidApp::main.
 */

#include <asteroidapp.h>
#include <qqml.h>

#include "nfcbackend.h"

int main(int argc, char *argv[])
{
    qmlRegisterType<NfcBackend>("org.asteroid.nfctools", 1, 0, "NfcBackend");
    return AsteroidApp::main(argc, argv);
}
