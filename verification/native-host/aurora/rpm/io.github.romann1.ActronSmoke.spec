Name: io.github.romann1.ActronSmoke
Summary: Native Actron verification on Aurora OS
Version: 0.1
Release: 1
License: MIT
URL: https://github.com/roman-n1/actron
Source0: %{name}-%{version}.tar.bz2
ExcludeArch: armv7hl
Requires: sailfishsilica-qt5 >= 0.10.9
BuildRequires: pkgconfig(auroraapp)
BuildRequires: pkgconfig(Qt5Core)
BuildRequires: pkgconfig(Qt5Qml)
BuildRequires: pkgconfig(Qt5Quick)

%description
Exercises the Kotlin/Native Actron state machine from a Qt/QML host.

%prep
%autosetup

%build
%qmake5
%make_build

%install
%qmake5_install

%files
%defattr(-,root,root,-)
%{_bindir}/%{name}
%defattr(644,root,root,-)
%{_datadir}/%{name}
%{_datadir}/applications/%{name}.desktop
%{_datadir}/icons/hicolor/*/apps/%{name}.png
