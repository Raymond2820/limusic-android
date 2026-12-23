import XCTest

/// P5's scene for 7.14e2: plays Billie Jean (word-synced lyrics) from search, opens the full player and its lyrics,
/// and holds it there while the app's scene probe (composeApp iosMain ScenePerfProbe.kt) logs `Scene probe:` lines
/// to app.log. The engine comes from the test runner's environment, so one build runs both:
/// `TEST_RUNNER_LIMUSIC_ENGINE=advanced xcodebuild test ... -only-testing:iosAppUITests/PlayerSceneUITests`
final class PlayerSceneUITests: XCTestCase {
    private var app: XCUIApplication!

    private func shot(_ name: String, wait: TimeInterval = 2) {
        Thread.sleep(forTimeInterval: wait)
        let a = XCTAttachment(screenshot: app.screenshot())
        a.name = name
        a.lifetime = .keepAlways
        add(a)
    }

    private func dump(_ name: String) {
        let a = XCTAttachment(string: app.debugDescription)
        a.name = name
        a.lifetime = .keepAlways
        add(a)
    }

    private func any(_ format: String, _ arg: String) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: format, arg)).firstMatch
    }

    func testClassicLyricsScene() {
        continueAfterFailure = true
        let env = ProcessInfo.processInfo.environment
        app = XCUIApplication()
        app.launchEnvironment["LIMUSIC_ENGINE"] = env["LIMUSIC_ENGINE"] ?? "standard"
        app.launchEnvironment["LIMUSIC_SCENE_PROBE"] = env["LIMUSIC_SCENE_PROBE"] ?? "5"
        app.launch()
        Thread.sleep(forTimeInterval: 8)

        app.staticTexts["Search"].firstMatch.tap()
        let field = app.textViews.firstMatch
        if field.waitForExistence(timeout: 5) {
            field.tap()
            field.typeText("Billie Jean Michael Jackson\n")
        }
        Thread.sleep(forTimeInterval: 6)
        dump("01-search-tree")
        shot("01-search", wait: 0)
        // The Songs filter, then its first row (rows carry no "Song" label).
        app.buttons["Songs"].firstMatch.tap()
        Thread.sleep(forTimeInterval: 5)
        dump("01b-songs-tree")
        app.staticTexts.matching(NSPredicate(format: "label == %@", "Billie Jean")).firstMatch.tap()
        Thread.sleep(forTimeInterval: 10)
        dump("02-playing-tree")
        shot("02-playing", wait: 0)

        // The mini player: its title opens the full player.
        any("label BEGINSWITH %@", "Billie Jean").tap()
        Thread.sleep(forTimeInterval: 4)
        dump("03-player-tree")
        shot("03-player", wait: 0)
        // The lyrics button has no label: the third of the bottom row's buttons (402 x 874 pt screen).
        app.coordinate(withNormalizedOffset: CGVector(dx: 154.0 / 402.0, dy: 805.0 / 874.0)).tap()
        shot("04-lyrics", wait: 4)
        dump("04-lyrics-tree")

        // The window the probe's lines are read from (with the marquee settled).
        let hold = Double(env["LIMUSIC_SCENE_HOLD"] ?? "40") ?? 40
        Thread.sleep(forTimeInterval: hold)
        shot("05-lyrics-end", wait: 0)
    }
}
