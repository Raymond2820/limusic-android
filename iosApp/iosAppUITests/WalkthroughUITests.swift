import XCTest

/// Taps through the main screens and attaches a screenshot of each, so a headless simulator run can be checked by eye.
final class WalkthroughUITests: XCTestCase {
    private var app: XCUIApplication!

    override func setUp() {
        continueAfterFailure = true
        app = XCUIApplication()
        app.launch()
    }

    private func shot(_ name: String, wait: TimeInterval = 4) {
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

    private func relaunch() {
        app.terminate()
        app.launch()
        Thread.sleep(forTimeInterval: 8)
    }

    private func button(_ prefix: String) -> XCUIElement {
        app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", prefix)).firstMatch
    }

    private func search(_ query: String) {
        app.staticTexts["Search"].firstMatch.tap()
        let field = app.textViews.firstMatch
        if field.waitForExistence(timeout: 5) {
            field.tap()
            field.typeText("\(query)\n")
        }
        Thread.sleep(forTimeInterval: 6)
    }

    func testWalkthrough() {
        shot("01-home", wait: 8)

        // Search, then the artist page from the top result.
        search("Pentatonix")
        shot("02-search-results", wait: 0)
        button("Pentatonix, Artist").tap()
        shot("03-artist", wait: 6)
        dump("03-artist-tree")
        app.swipeUp()
        shot("04-artist-scrolled")

        // Album page from the Albums filter.
        relaunch()
        search("Pentatonix")
        app.buttons["Albums"].firstMatch.tap()
        shot("05-search-albums")
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.3, dy: 0.36)).tap()
        shot("06-album", wait: 6)
        dump("06-album-tree")

        // A mood page from the Search tab.
        relaunch()
        app.staticTexts["Search"].firstMatch.tap()
        Thread.sleep(forTimeInterval: 3)
        button("Chill").tap()
        shot("08-mood", wait: 6)
    }

    func testPlaylistFromHome() {
        Thread.sleep(forTimeInterval: 8)
        app.swipeUp()
        // iOS scroll momentum runs for seconds; a tap while it runs only stops the scroll.
        Thread.sleep(forTimeInterval: 8)
        // Home shelves change with the season; YouTube's "... Hits" playlists are usually there.
        let playlist = app.buttons.matching(NSPredicate(format: "label CONTAINS 'Hits'")).firstMatch
        if playlist.waitForExistence(timeout: 5) {
            playlist.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.3)).tap()
        }
        shot("07-playlist", wait: 6)
        app.swipeUp()
        shot("07b-playlist-scrolled")
    }
}
