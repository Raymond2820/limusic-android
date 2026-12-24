import XCTest

/// 8.8: a left-edge swipe on iOS is Compose's back gesture (`ComposeUIViewController`, on by default), and the NavHost
/// pops on it like Android's back: a pushed page goes, the Search tab goes back to Home, Home stays.
/// 9.1: `PlatformBackHandler` is Compose's common `BackHandler` on iOS, so an in-screen state closes first (here the
/// search panel and the Classic player's lyrics view), as Android's back does; the next swipe pops the page.
final class BackGestureUITests: XCTestCase {
    private var app: XCUIApplication!

    override func setUp() {
        continueAfterFailure = true
        app = XCUIApplication()
        app.launch()
        Thread.sleep(forTimeInterval: 8)
    }

    private func shot(_ name: String, wait: TimeInterval = 3) {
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

    private func button(_ prefix: String) -> XCUIElement {
        app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", prefix)).firstMatch
    }

    /// A drag from the left screen edge to 80 % across, at mid height.
    private func edgeSwipe() {
        let start = app.coordinate(withNormalizedOffset: CGVector(dx: 0.0, dy: 0.5))
        let end = app.coordinate(withNormalizedOffset: CGVector(dx: 0.8, dy: 0.5))
        start.press(forDuration: 0.05, thenDragTo: end)
    }

    /// A pushed destination (a mood page from the Search tab) is popped by the edge swipe.
    func testEdgeSwipePopsDestination() {
        app.staticTexts["Search"].firstMatch.tap()
        Thread.sleep(forTimeInterval: 3)
        let chill = button("Chill")
        XCTAssertTrue(chill.waitForExistence(timeout: 10), "no Chill mood on the Search tab")
        chill.tap()
        shot("01-mood", wait: 6)
        XCTAssertFalse(chill.isHittable, "the mood page didn't open")

        edgeSwipe()
        shot("02-after-swipe")
        dump("02-after-swipe-tree")
        XCTAssertTrue(button("Chill").waitForExistence(timeout: 5) && button("Chill").isHittable,
                      "edge swipe didn't go back to the Search tab")

        // The Search tab sits above Home in the back stack (as on Android): the swipe goes to Home.
        edgeSwipe()
        shot("03-search-root-swipe")
        XCTAssertTrue(isHome(), "a swipe on the Search tab didn't go to Home")

        // Home is the start destination: nothing to pop, the app stays up on Home.
        edgeSwipe()
        shot("04-home-swipe")
        XCTAssertEqual(app.state, .runningForeground)
        XCTAssertTrue(isHome(), "a swipe on Home left Home")
    }

    private func isHome() -> Bool {
        app.staticTexts["Shortcuts"].waitForExistence(timeout: 5)
    }

    /// The search panel (suggestions) is an in-screen state behind `PlatformBackHandler`: the first swipe closes it (the
    /// keyboard goes, the Search tab stays), the second pops the Search tab to Home.
    func testEdgeSwipeOnSearchPanel() {
        app.staticTexts["Search"].firstMatch.tap()
        Thread.sleep(forTimeInterval: 3)
        let field = app.textViews.firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        field.tap()
        field.typeText("pentatonix")
        shot("11-panel-open")
        dump("11-panel-open-tree")
        XCTAssertTrue(app.keyboards.firstMatch.exists, "no keyboard with the search panel open")

        edgeSwipe()
        shot("12-panel-after-swipe")
        dump("12-panel-after-swipe-tree")
        XCTAssertEqual(app.state, .runningForeground)
        XCTAssertFalse(isHome(), "the swipe on the search panel popped the Search tab instead of closing the panel")
        XCTAssertFalse(app.keyboards.firstMatch.exists, "the search panel (and its keyboard) didn't close")

        edgeSwipe()
        shot("13-search-after-second-swipe")
        XCTAssertTrue(isHome(), "the second swipe didn't go to Home")
    }

    /// The Classic player's lyrics view is an in-screen state too: the swipe goes back to the player, not further.
    /// Needs the network (search and play), and the Classic style (the simulator's default).
    func testEdgeSwipeOnPlayerLyrics() {
        app.staticTexts["Search"].firstMatch.tap()
        let field = app.textViews.firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        field.tap()
        field.typeText("Billie Jean Michael Jackson\n")
        Thread.sleep(forTimeInterval: 6)
        app.buttons["Songs"].firstMatch.tap()
        Thread.sleep(forTimeInterval: 5)
        app.staticTexts.matching(NSPredicate(format: "label == %@", "Billie Jean")).firstMatch.tap()
        Thread.sleep(forTimeInterval: 10)
        // The mini player: its title opens the full player.
        app.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH %@", "Billie Jean")).firstMatch.tap()
        shot("21-player", wait: 4)
        dump("21-player-tree")
        XCTAssertTrue(app.staticTexts["Now Playing"].waitForExistence(timeout: 5), "the full player didn't open")
        // The lyrics button has no label: the third of the bottom row's buttons (402 x 874 pt screen), as in PlayerSceneUITests.
        app.coordinate(withNormalizedOffset: CGVector(dx: 154.0 / 402.0, dy: 805.0 / 874.0)).tap()
        shot("22-lyrics", wait: 4)
        dump("22-lyrics-tree")
        XCTAssertTrue(app.staticTexts["Lyrics"].exists && !app.staticTexts["Now Playing"].exists, "the lyrics view didn't open")

        edgeSwipe()
        shot("23-after-swipe")
        dump("23-after-swipe-tree")
        XCTAssertEqual(app.state, .runningForeground)
        XCTAssertTrue(app.staticTexts["Now Playing"].waitForExistence(timeout: 5), "the swipe didn't go back from the lyrics to the player")
        XCTAssertFalse(app.staticTexts["Lyrics"].exists, "the lyrics view is still open")
        XCTAssertFalse(isHome(), "the swipe left the player instead of closing its lyrics view")
    }
}
