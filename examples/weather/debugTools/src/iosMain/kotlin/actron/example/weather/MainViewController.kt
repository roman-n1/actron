package actron.example.weather

import actron.example.weather.app.debug.IosRecordingFiles
import actron.example.weather.app.debug.IosSimulatorRecordingShare
import actron.example.weather.app.debug.LocalIosRecordingFiles
import actron.example.weather.app.debug.LocalWeatherShareChannel
import actron.example.weather.app.debug.Render
import actron.example.weather.app.debug.SimulatorRecordingShareAction
import actron.example.weather.app.debug.WeatherDebugLayout
import actron.example.weather.app.debug.WeatherSettings
import actron.example.weather.app.debug.WeatherShareChannel
import actron.example.weather.app.debug.WeatherShareExtra
import actron.example.weather.app.debug.restorableWeatherRoot
import actron.example.weather.app.debug.retainedWeatherHistory
import actron.example.weather.app.theme.WeatherTheme
import actron.example.weather.core.network.weatherHttpClient
import actron.example.weather.feature.cities.data.OpenMeteoCitySearchRepository
import actron.example.weather.feature.weather.data.OpenMeteoHourlyRepository
import actron.example.weather.feature.weather.data.OpenMeteoWeatherRepository
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.ComposeUIViewController
import com.arkivanov.decompose.DefaultComponentContext
import com.arkivanov.essenty.lifecycle.ApplicationLifecycle
import kotlinx.coroutines.Dispatchers
import platform.UIKit.UIViewController

fun MainViewController(files: IosRecordingFiles): UIViewController = weatherViewController(files, WeatherShareChannel.Usb) {}

fun MainSimulatorPreviewViewController(
    files: IosRecordingFiles,
    writer: IosSimulatorRecordingShare,
): UIViewController = weatherViewController(files, WeatherShareChannel.Simulator) { start -> SimulatorRecordingShareAction(writer, start = start) }

private fun weatherViewController(
    files: IosRecordingFiles,
    shareChannel: WeatherShareChannel,
    shareExtra: WeatherShareExtra,
): UIViewController =
    ComposeUIViewController {
        val client = remember { weatherHttpClient() }
        val lifecycle = remember { ApplicationLifecycle() }
        val componentContext = remember { DefaultComponentContext(lifecycle) }
        val history = remember { retainedWeatherHistory(componentContext) }
        val settings = remember { WeatherSettings() }
        val root =
            remember {
                val uiContext = Dispatchers.Main
                restorableWeatherRoot(context = componentContext, weather = OpenMeteoWeatherRepository(client), cities = OpenMeteoCitySearchRepository(client), hourly = OpenMeteoHourlyRepository(client), history = history, settings = settings, uiContext = uiContext)
            }
        DisposableEffect(root) {
            onDispose {
                lifecycle.destroy()
                client.close()
            }
        }
        CompositionLocalProvider(LocalIosRecordingFiles provides files, LocalWeatherShareChannel provides shareChannel) {
            WeatherTheme {
                Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                    WeatherDebugLayout(
                        history = history,
                        settings = settings,
                        shareExtra = shareExtra,
                    ) { root.Render() }
                }
            }
        }
    }
