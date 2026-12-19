# Forecast fault lab (Android debug)

Open the Weather settings and choose **Forecast fault lab**. This separate lab
loads the current weather for Paris through the same WeatherRepository port as
the app, but its own typed ReadForecast command and short timeout. It does not
intercept or alter the ordinary forecast screen or its saved recordings.

- **Simulate offline** and **Use sample reply** do not call the repository.
- **Delay 3 s** times out at 2 s. The abandoned command never starts the read.
- **Reset rule**, then **Load / retry**, uses the normal repository. Opening the
  lab or changing its rule does not start a read. Closing it cancels pending work.

```sh
./gradlew :weather:androidApp:testDebugUnitTest --tests '*ForecastFaultLabTest'
```

The test uses the real command executor with a fake repository and virtual time.
Controls are in Android's debug source set; the ordinary app and saved version-5
forecast definition are unchanged.
