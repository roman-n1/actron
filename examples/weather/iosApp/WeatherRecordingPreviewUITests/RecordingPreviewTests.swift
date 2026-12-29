import XCTest

final class RecordingPreviewTests: XCTestCase {
    @MainActor
    func testCancelAndConfirmUseOnlyTheDisplayedRecording() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--actron-weather-preview-ui-fixture", "-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launch()
        XCTAssertTrue(app.staticTexts["Synthetic recording preview"].waitForExistence(timeout: 20))

        let export = app.buttons["Export"]
        XCTAssertTrue(export.waitForExistence(timeout: 5))
        export.tap()
        let advanced = app.staticTexts["History advanced"]
        XCTAssertTrue(advanced.waitForExistence(timeout: 5))
        app.buttons["Cancel"].tap()
        XCTAssertTrue(app.staticTexts["Writes: 0"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["Send synthetic snapshot"].exists)

        export.tap()
        XCTAssertTrue(advanced.waitForExistence(timeout: 5))
        app.buttons["Send synthetic snapshot"].tap()
        let notice = app.buttons["OK"]
        XCTAssertTrue(notice.waitForExistence(timeout: 5))
        notice.tap()

        XCTAssertTrue(app.staticTexts["Writes: 1"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["Original preview bytes"].exists)
        XCTAssertFalse(app.buttons["Send synthetic snapshot"].exists)
    }

    @MainActor
    func testExplicitSimulatorSend() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--actron-weather-preview-loopback-fixture", "-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launch()
        XCTAssertTrue(app.staticTexts["Synthetic Simulator handoff"].waitForExistence(timeout: 20))

        let export = app.buttons["Export"]
        XCTAssertTrue(export.waitForExistence(timeout: 5))
        export.tap()
        let button = app.buttons["Send to Desktop from Simulator"]
        XCTAssertTrue(button.waitForExistence(timeout: 5))
        app.buttons["Cancel"].tap()
        XCTAssertTrue(app.staticTexts["Transfers attempted: 0"].waitForExistence(timeout: 5))
        XCTAssertFalse(button.exists)

        export.tap()
        XCTAssertTrue(app.staticTexts["Retry history advanced"].waitForExistence(timeout: 5))
        XCTAssertTrue(button.waitForExistence(timeout: 5))
        button.tap()
        XCTAssertTrue(app.staticTexts["Bytes written locally. Check the Desktop viewer to confirm receipt."]
            .waitForExistence(timeout: 10))
        app.buttons["OK"].tap()
        XCTAssertTrue(app.staticTexts["Transfers attempted: 1"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["Original Retry bytes"].exists)
        XCTAssertFalse(button.exists)
    }

    @MainActor
    func testMobileSafariWeatherRetry() async throws {
        try XCTSkipUnless(ProcessInfo.processInfo.environment["ACTRON_MOBILE_SAFARI_WITNESS"] == "1",
                          "Run only through the disposable Simulator witness")
        continueAfterFailure = false
        let safari = XCUIApplication(bundleIdentifier: "com.apple.mobilesafari")
        safari.activate()
        let language = NSPredicate(format: "label == %@ OR label == %@", "Continue", "Продолжить")
        let continueButton = safari.buttons.matching(language).firstMatch
        let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")
        let systemContinue = springboard.buttons.matching(language).firstMatch
        if continueButton.waitForExistence(timeout: 2) { continueButton.tap() }
        else if systemContinue.waitForExistence(timeout: 2) { systemContinue.tap() }
        // Request local navigation only after first-run Safari is ready. The host
        // owns the newly created device and opens its exact local test URL.
        let rawURL = try XCTUnwrap(ProcessInfo.processInfo.environment["ACTRON_MOBILE_SAFARI_URL"])
        let baseURL = try XCTUnwrap(URL(string: rawURL))
        XCTAssertEqual(baseURL.scheme, "http")
        XCTAssertEqual(baseURL.host, "127.0.0.1")
        let (_, response) = try await URLSession.shared.data(from: baseURL.appendingPathComponent("__ready"))
        XCTAssertEqual((response as? HTTPURLResponse)?.statusCode, 204)
        let web = safari.webViews.firstMatch
        XCTAssertTrue(web.waitForExistence(timeout: 25), safari.debugDescription)
        let search = web.textViews.firstMatch
        XCTAssertTrue(search.waitForExistence(timeout: 20), safari.debugDescription)
        XCTAssertTrue(search.isHittable, safari.debugDescription)
        search.tap()
        // The real Compose canvas activates a hidden editable DOM node; the
        // exposed TextView itself has no AX keyboard focus. Tap actual keys.
        XCTAssertTrue(safari.keyboards.firstMatch.waitForExistence(timeout: 10), safari.debugDescription)
        for letter in ["т", "е", "с", "т"] {
            let key = safari.keys[letter]
            XCTAssertTrue(key.waitForExistence(timeout: 5), safari.debugDescription)
            key.tap()
        }
        let retry = web.buttons.matching(NSPredicate(format:"label == %@ OR label == %@", "Retry", "Повторить")).firstMatch
        XCTAssertTrue(retry.waitForExistence(timeout: 20), safari.debugDescription)
        let error = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        error.name = "Mobile Safari actual error before Retry"
        error.lifetime = .keepAlways
        add(error)
        XCTAssertTrue(retry.isHittable, safari.debugDescription)
        retry.tap()
        let result = web.descendants(matching: .any).matching(NSPredicate(format:"label CONTAINS[c] %@", "Witness City")).firstMatch
        XCTAssertTrue(result.waitForExistence(timeout: 20), safari.debugDescription)
        XCTAssertTrue(result.isHittable, safari.debugDescription)
        let screen = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        screen.name = "Mobile Safari actual Weather Retry result"
        screen.lifetime = .keepAlways
        add(screen)
        print("ACTRON MOBILE SAFARI: real Retry button and rendered Witness City")
    }

}
