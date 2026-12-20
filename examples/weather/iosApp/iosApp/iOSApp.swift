import SwiftUI

@main
struct iOSApp: App {
    init() {
        #if DEBUG && targetEnvironment(simulator)
        WeatherSimulatorHandoff.runSyntheticProbe()
        #endif
    }

    var body: some Scene {
        WindowGroup {
            ContentView()
        }
    }
}
