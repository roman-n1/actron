TEMPLATE = app
TARGET = smoke-controller-real-library-test
QT = core
CONFIG += console c++11
CONFIG -= app_bundle
isEmpty(ACTRON_NATIVE_LIB): error("Supply an absolute path to libactron_smoke.so")
!exists($$ACTRON_NATIVE_LIB): error("The selected native Actron library does not exist")
SOURCES = real_library.cpp ../src/SmokeController.cpp
HEADERS = ../src/SmokeController.h
INCLUDEPATH += ../src
LIBS += -L$$dirname(ACTRON_NATIVE_LIB) -lactron_smoke
PRE_TARGETDEPS += $$ACTRON_NATIVE_LIB
QMAKE_RPATHDIR += $$dirname(ACTRON_NATIVE_LIB)
