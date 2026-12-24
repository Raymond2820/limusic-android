import XCTest

/// 8.1: the document pickers from Settings > Data. Restore's picker cancelled (no crash, no toast); Import
/// playlists picks `Fixtures/limusic-import-fixture.json`, which the app copies into its Documents at launch
/// (`LIMUSIC_PICKER_FIXTURE`), from On My iPhone > Limusic, and the result dialog must count it.
/// 8.4: Backup's folder picker opens in On My iPhone > Limusic; Open saves the backup there (check it with
/// `unzip -t` in the app's Documents afterwards).
/// `xcodebuild test ... -only-testing:iosAppUITests/PickerUITests`
final class PickerUITests: XCTestCase {
    private var app: XCUIApplication!
    private let fixtureName = "limusic-import-fixture"

    override func setUp() {
        continueAfterFailure = false
        app = XCUIApplication()
        let fixture = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
            .appendingPathComponent("Fixtures/\(fixtureName).json").path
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

    /// Settings > Data, scrolled until the row titled [title] can be tapped.
    private func dataRow(_ title: String, format: String = "label BEGINSWITH %@") -> XCUIElement {
        // Home's settings icon has no label: the rightmost button of the top bar (402 pt wide screen).
        app.coordinate(withNormalizedOffset: CGVector(dx: 374.0 / 402.0, dy: 98.0 / 874.0)).tap()
        Thread.sleep(forTimeInterval: 3)
        any("label BEGINSWITH %@", "Data").tap()
        Thread.sleep(forTimeInterval: 3)
        let row = any(format, title)
        for _ in 0..<8 where !(row.exists && row.isHittable) {
            app.swipeUp()
            Thread.sleep(forTimeInterval: 8)
        }
        XCTAssertTrue(row.exists && row.isHittable, "\(title) row")
        return row
    }

    func testRestoreCancel() {
        dataRow("Restore").tap()
        let cancel = app.buttons["Cancel"].firstMatch
        XCTAssertTrue(cancel.waitForExistence(timeout: 15), "picker's Cancel")
        shot("restore-picker")
        dump("restore-picker-tree")
        cancel.tap()
        shot("restore-cancelled", wait: 3)
        XCTAssertEqual(app.state, .runningForeground, "app still running")
        XCTAssertFalse(any("label CONTAINS %@", "Restore in progress").exists, "no restore toast")
        XCTAssertFalse(any("label CONTAINS %@", "Restore Failed").exists, "no failure toast")
        XCTAssertTrue(any("label BEGINSWITH %@", "Restore").exists, "back on Settings > Data")
    }

    func testImportPickedFixture() {
        dataRow("Import playlists").tap()
        XCTAssertTrue(app.buttons["Cancel"].firstMatch.waitForExistence(timeout: 15), "picker up")
        shot("import-picker")
        dump("import-picker-tree")
        // The picker opens on Recents or wherever it was last; go to Browse > On My iPhone > Limusic.
        let browse = app.buttons["Browse"].firstMatch
        if browse.exists { browse.tap(); Thread.sleep(forTimeInterval: 2) }
        // Taps on a folder cell don't open it in the remote picker; its Search finds the file in any folder.
        // Cells, not any element: the app itself is labelled "Limusic" too.
        let file = app.cells.matching(NSPredicate(format: "label BEGINSWITH %@", fixtureName)).firstMatch
        let field = app.searchFields.firstMatch
        if field.waitForExistence(timeout: 5) {
            field.tap()
            Thread.sleep(forTimeInterval: 1)
            field.typeText(fixtureName)
            Thread.sleep(forTimeInterval: 3)
        }
        shot("import-picker-search", wait: 0)
        if !file.waitForExistence(timeout: 8) { dump("import-picker-no-file") }
        XCTAssertTrue(file.exists, "fixture in the picker")
        file.tap()
        let result = any("label CONTAINS %@", "Created 1 playlists and imported 2 songs")
        let found = result.waitForExistence(timeout: 20)
        shot("import-result", wait: 0)
        if !found { dump("import-result-tree") }
        XCTAssertTrue(found, "import result dialog")
        XCTAssertTrue(any("label CONTAINS %@", "1 entries were skipped").exists, "the missing song skipped")
    }

    func testBackupIntoFiles() {
        // The row's own subtitle: "Backup" alone also matches the group's title.
        dataRow("Save your library", format: "label CONTAINS %@").tap()
        let open = app.buttons["Open"].firstMatch
        XCTAssertTrue(open.waitForExistence(timeout: 15), "folder picker's Open")
        shot("backup-picker")
        dump("backup-picker-tree")
        open.tap()
        // The toasts (a library's own view) don't reliably reach XCUITest; success is checked from the shell:
        // the file in Documents passes `unzip -t`, app.log has `backup: written into the folder (coordinated)`.
        shot("backup-result", wait: 5)
        XCTAssertFalse(app.alerts.firstMatch.exists, "no failure alert")
        XCTAssertFalse(any("label CONTAINS %@", "Backup create failed").exists, "no failure")
        XCTAssertFalse(any("label CONTAINS %@", "Include downloaded songs").exists, "Back up downloads hidden on iOS")
        XCTAssertEqual(app.state, .runningForeground, "app still running")
    }
}
