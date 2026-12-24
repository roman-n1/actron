TEMPLATE = app
TARGET = io.github.romann1.ActronSmoke
QT += quick
CONFIG += c++11 auroraapp
PKGCONFIG += auroraapp

isEmpty(ACTRON_NATIVE_LIB): ACTRON_NATIVE_LIB = $$PWD/native/libactron_smoke.a
!exists($$ACTRON_NATIVE_LIB): error("Stage the target-ABI Actron smoke library first")

SOURCES += src/main.cpp src/SmokeController.cpp
HEADERS += src/SmokeController.h

LIBS += $$quote($$ACTRON_NATIVE_LIB) -ldl -lpthread -lm
PRE_TARGETDEPS += $$ACTRON_NATIVE_LIB

AURORAAPP_ICONS = 86x86 108x108 128x128 172x172
DISTFILES += $$ACTRON_NATIVE_LIB  rpm/io.github.romann1.ActronSmoke.spec
