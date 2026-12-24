import XCTest

/// 8.8: a left-edge swipe on iOS is Compose's back gesture (`ComposeUIViewController`, on by default), and the NavHost
/// pops on it like Android's back: a pushed page goes, the Search tab goes back to Home, Home stays. `PlatformBackHandler`
/// is a no-op on iOS, so in-screen states (here the search panel) are skipped: the swipe pops the whole destination.
/// These tests pin today's behaviour; when `PlatformBackHandler` is implemented, the panel test should expect the panel to close.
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

    /// The search panel (suggestions) is an in-screen state behind `PlatformBackHandler` (a no-op on iOS): the swipe doesn't
    /// close it but pops the Search tab to Home. Android's back closes the panel first.
    func testEdgeSwipeOnSearchPanel() {
        app.staticTexts["Search"].firstMatch.tap()
        Thread.sleep(forTimeInterval: 3)
        let field = app.textViews.firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        field.tap()
        field.typeText("pentatonix")
        shot("11-panel-open")
        dump("11-panel-open-tree")

        edgeSwipe()
        shot("12-panel-after-swipe")
        XCTAssertEqual(app.state, .runningForeground)
        XCTAssertTrue(isHome(), "the swipe on the search panel no longer goes to Home: PlatformBackHandler may work now")
    }
}
