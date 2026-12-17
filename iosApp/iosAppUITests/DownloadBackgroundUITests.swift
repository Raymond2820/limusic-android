import XCTest

/// Runs the download background self-test (composeApp iosMain DownloadBackgroundSelfTest.kt) the way a user would:
/// allows notifications when the app asks, then goes to the Home Screen while the downloads are held, and waits.
/// The result is in app.log (`Download background self-test: PASS/FAIL`), not in this test's outcome.
/// `xcodebuild test ... -only-testing:iosAppUITests/DownloadBackgroundUITests`
final class DownloadBackgroundUITests: XCTestCase {
    func testDownloadsInBackground() {
        let app = XCUIApplication()
        app.launchEnvironment["LIMUSIC_SELFTEST_DOWNLOAD_BACKGROUND"] = "1"
        app.launch()
        // Asked the first time downloads run with the app in front (the self-test's first download, ~3 s in).
        let allow = XCUIApplication(bundleIdentifier: "com.apple.springboard").buttons["Allow"]
        if allow.waitForExistence(timeout: 30) { allow.tap() }
        // The self-test's hold check takes ~10 s on a fast network; it then waits up to 60 s for the background.
        Thread.sleep(forTimeInterval: 25)
        XCUIDevice.shared.press(.home)
        Thread.sleep(forTimeInterval: 90)
    }
}
