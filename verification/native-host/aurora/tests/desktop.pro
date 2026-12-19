TEMPLATE = app
TARGET = smoke-controller-test
QT = core
CONFIG += console c++11
CONFIG -= app_bundle
SOURCES = lifecycle.cpp ../src/SmokeController.cpp
HEADERS = ../src/SmokeController.h
INCLUDEPATH += ../src
