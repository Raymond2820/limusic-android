import XCTest

/// 8.3: Spotify import on iOS. Library > New playlist > Import from Spotify, then
/// - `testExportFile`: Choose file picks `Fixtures/limusic-spotify-export.zip` (placed in Documents at launch through
///   `LIMUSIC_PICKER_FIXTURE`, like `PickerUITests`); the preview lists its three lists; only "Spotify fixture 8.3"
///   (one song) is matched (network) and created on this phone.
/// - `testPastedLink`: a public playlist link typed into the link field previews.
/// `xcodebuild test ... -only-testing:iosAppUITests/SpotifyImportUITests`
final class SpotifyImportUITests: XCTestCase {
    private var app: XCUIApplication!
    private let fixtureName = "limusic-spotify-export"
    private let link = "https://open.spotify.com/playlist/37i9dQZF1DX4UtSsGT1Sbe"

    override func setUp() {
        continueAfterFailure = false
        app = XCUIApplication()
        let fixture = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
            .appendingPathComponent("Fixtures/\(fixtureName).zip").path
        app.launchEnvironment["LIMUSIC_PICKER_FIXTURE"] = fixture
        app.launch()
        Thread.sleep(forTimeInterval: 8)
    }

    private func shot(_ name: String, wait: TimeInterval = 2) {
        Thread.sleep(forTimeInterval: wait)
        let a = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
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

    private func any(_ format: String, _ text: String) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: format, text)).firstMatch
    }

    private func waitFor(_ element: XCUIElement, _ what: String, timeout: TimeInterval = 15) {
        let found = element.waitForExistence(timeout: timeout)
        if !found { shot("missing-\(what)", wait: 0); dump("missing-\(what)-tree") }
        XCTAssertTrue(found, what)
    }

    /// Library > + (the top bar's unlabelled icons, right to left: notifications, history, add) > Import from Spotify.
    private func openImport() {
        any("label == %@", "Library").tap()
        Thread.sleep(forTimeInterval: 3)
        // The title row's icons, left to right, none labelled: search, add, history, notifications, insights.
        // By frame only (the chips below sit off screen too, and isHittable throws on those).
        // The title, not the tab bar's "Library".
        let title = app.staticTexts.matching(NSPredicate(format: "label == %@", "Library")).allElementsBoundByIndex
            .map { $0.frame }.min { $0.minY < $1.minY } ?? .zero
        let icons = app.buttons.allElementsBoundByIndex
            .filter { $0.label.isEmpty && $0.frame.minX > title.maxX && abs($0.frame.midY - title.midY) < 12 }
            .sorted { $0.frame.minX < $1.frame.minX }
        if icons.count < 3 { shot("library-top-bar", wait: 0); dump("library-top-bar-tree") }
        XCTAssertGreaterThanOrEqual(icons.count, 3, "Library's title-row icons")
        icons[1].tap()
        let entry = any("label BEGINSWITH %@", "Import from Spotify")
        waitFor(entry, "Import from Spotify in the New playlist sheet", timeout: 5)
        shot("new-playlist-sheet", wait: 1)
        entry.tap()
        // A job left from an earlier run opens on its last step; start again from the source screen.
        let source = any("label == %@", "Paste a link")
        if !source.waitForExistence(timeout: 5) {
            for label in ["Start over", "Done"] where any("label == %@", label).exists { any("label == %@", label).tap() }
        }
        waitFor(source, "import screen")
    }

    func testExportFile() {
        openImport()
        // Below the fold, and not in the tree until scrolled to.
        let choose = any("label == %@", "Choose file")
        for _ in 0..<4 where !(choose.exists && choose.isHittable) {
            app.swipeUp()
            Thread.sleep(forTimeInterval: 8)
        }
        waitFor(choose, "Choose file", timeout: 2)
        choose.tap()
        XCTAssertTrue(app.buttons["Cancel"].firstMatch.waitForExistence(timeout: 15), "picker up")
        let browse = app.buttons["Browse"].firstMatch
        if browse.exists { browse.tap(); Thread.sleep(forTimeInterval: 2) }
        // Folder-cell taps do nothing under XCUITest; the picker's Search finds the file (see PickerUITests).
        let file = app.cells.matching(NSPredicate(format: "label BEGINSWITH %@", fixtureName)).firstMatch
        let field = app.searchFields.firstMatch
        if field.waitForExistence(timeout: 5) {
            field.tap()
            Thread.sleep(forTimeInterval: 1)
            field.typeText(fixtureName)
            Thread.sleep(forTimeInterval: 3)
        }
        waitFor(file, "fixture in the picker", timeout: 8)
        file.tap()

        // The preview: the three lists of the export, all ticked.
        waitFor(any("label CONTAINS %@", "Spotify fixture second"), "preview of the export", timeout: 20)
        XCTAssertTrue(any("label CONTAINS %@", "Liked Songs").exists, "Liked Songs listed")
        XCTAssertTrue(any("label CONTAINS %@", "Spotify fixture 8.3").exists, "first playlist listed")
        XCTAssertTrue(any("label BEGINSWITH %@", "Find 4 songs").exists, "4 songs ticked")
        shot("preview", wait: 1)

        // Only the one-song playlist.
        any("label == %@", "Select none").tap()
        Thread.sleep(forTimeInterval: 1)
        any("label CONTAINS %@", "Spotify fixture 8.3").tap()
        let find = any("label BEGINSWITH %@", "Find 1 songs")
        waitFor(find, "one song ticked", timeout: 5)
        find.tap()

        // Matching goes about one song every two seconds; then the review.
        waitFor(any("label == %@", "Have a look"), "review", timeout: 90)
        shot("review", wait: 1)
        any("label == %@", "Create playlist").tap()
        Thread.sleep(forTimeInterval: 2)
        // Signed in: pick This phone; signed out the sheet says it stays on the phone.
        let device = any("label BEGINSWITH %@", "This phone")
        if device.exists { device.tap(); Thread.sleep(forTimeInterval: 1) }
        shot("create-sheet", wait: 0)
        let create = app.descendants(matching: .any).matching(NSPredicate(format: "label == %@", "Create playlist"))
        create.element(boundBy: create.count - 1).tap()
        waitFor(any("label == %@", "You're all set"), "import done", timeout: 60)
        shot("done", wait: 1)
    }

    func testPastedLink() {
        openImport()
        // Compose's text field shows as a TextView labelled with its placeholder.
        let field = app.textViews.firstMatch
        waitFor(field, "link field", timeout: 5)
        field.tap()
        Thread.sleep(forTimeInterval: 1)
        field.typeText(link)
        any("label == %@", "Continue").tap()
        // The single-list preview: its name, "N songs" and the Find button.
        waitFor(any("label BEGINSWITH %@", "Find "), "link preview", timeout: 30)
        XCTAssertTrue(any("label CONTAINS %@", " songs").exists, "song count shown")
        XCTAssertFalse(any("label CONTAINS %@", "Spotify changed").exists, "no spotify_changed error")
        shot("link-preview", wait: 1)
        dump("link-preview-tree")
    }
}
