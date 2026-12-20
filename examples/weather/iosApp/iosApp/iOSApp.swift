import SwiftUI

@main
struct iOSApp: App {
    init() {
        #if DEBUG && targetEnvironment(simulator)
        WeatherSimulatorHandoff.runFromLaunchArguments()
        #endif
    }

    var body: some Scene {
        WindowGroup {
            ContentView()
        }
    }
}
