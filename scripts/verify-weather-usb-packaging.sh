#!/usr/bin/env bash
set -euo pipefail

sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:?Android SDK is required}}
analyzer="$sdk/cmdline-tools/latest/bin/apkanalyzer"
if [[ ! -x "$analyzer" ]]; then
  analyzer=$(command -v apkanalyzer)
fi
debug=$("$analyzer" dex packages --defined-only "$1")
plain=$("$analyzer" dex packages --defined-only "$2")
for class in actron.example.weather.android.UsbWeatherWriteKt actron.example.weather.android.UsbWeatherShareActionKt; do
  grep -Fq "$class" <<< "$debug"
  if grep -Fq "$class" <<< "$plain"; then
    echo "USB debug sender leaked into the plain release APK: $class" >&2
    exit 1
  fi
done
echo "Weather debug APK contains the USB action and sender; the plain release APK does not"

# The synthetic live observation fixture is test-source-only on Android as on Desktop.
for class in actron.example.weather.app.debug.OfflineObservationWire actron.example.weather.app.debug.OfflineObservationControlWire actron.example.weather.app.debug.OfflineWeatherMessageSessionKt actron.developer.session.ReadOnlyMessageSession actron.developer.session.ReadSessionControl actron.developer.session.ProtectedReadStream actron.developer.session.ReadSessionReply actron.developer.session.ReadSessionConsent actron.developer.session.ReadOwnerDecision actron.example.weather.app.debug.WeatherBrowserControlFixture actron.example.weather.app.debug.ViewerControlProbeKt actron.example.weather.app.debug.OfflineObservationPacket actron.example.weather.app.debug.OfflineObservationMode actron.example.weather.app.debug.OfflineViewerAdmissionSignal actron.example.weather.app.debug.OfflineWeatherObservationPipe actron.example.weather.app.debug.OfflineWeatherObservationView actron.example.weather.app.debug.OfflineObservationPoll actron.example.weather.app.debug.OfflineObservationPayload actron.example.weather.app.debug.OfflineSearchObservation actron.example.weather.app.debug.OfflineObservationDelivery actron.example.weather.app.debug.OfflineObservationViewStatus actron.example.weather.app.debug.OfflineViewerRequest actron.example.weather.app.debug.OfflineViewerAttachResult actron.example.weather.app.debug.OfflineViewerAttachment actron.example.weather.app.debug.OfflineViewerDelivery actron.example.weather.app.debug.OfflineSearchPhase actron.example.weather.app.debug.ProtectedOfflineWeatherViewer actron.example.weather.app.debug.OfflineWeatherViewerRouter actron.example.weather.app.debug.ProtectedAndroidObservationTest actron.example.weather.app.debug.OfflineDeviceViewerIdentity actron.example.weather.app.debug.OfflineDeviceViewerIdentityKt actron.example.weather.app.debug.ProtectedAndroidOwnerActivity actron.example.weather.app.debug.ProtectedAndroidOwnerSession actron.example.weather.app.debug.ProtectedOwnerConsent; do
  if grep -Fq "$class" <<< "$debug" || grep -Fq "$class" <<< "$plain"; then
    echo "Protected observation fixture leaked into an application APK: $class" >&2
    exit 1
  fi
done
echo "Weather debug and plain release APKs exclude the protected observation fixture"
