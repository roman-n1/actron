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
}
