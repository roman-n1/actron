TEMPLATE = app
TARGET = io.github.romann1.ActronSmoke
QT += quick
CONFIG += c++11 auroraapp
PKGCONFIG += auroraapp

isEmpty(ACTRON_NATIVE_LIB): ACTRON_NATIVE_LIB = $$PWD/native/libactron_smoke.so
!exists($$ACTRON_NATIVE_LIB): error("Stage the target-ABI Actron smoke library first")

SOURCES += src/main.cpp src/SmokeController.cpp
HEADERS += src/SmokeController.h

LIBS += -L$$dirname(ACTRON_NATIVE_LIB) -lactron_smoke
PRE_TARGETDEPS += $$ACTRON_NATIVE_LIB
QMAKE_RPATHDIR += /usr/share/$$TARGET/lib

AURORAAPP_ICONS = 86x86 108x108 128x128 172x172
DISTFILES += $$ACTRON_NATIVE_LIB  rpm/io.github.romann1.ActronSmoke.spec

native.files = $$ACTRON_NATIVE_LIB
native.path = /usr/share/$$TARGET/lib
INSTALLS += native
