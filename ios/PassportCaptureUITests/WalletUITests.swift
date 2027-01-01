import XCTest

final class WalletUITests: XCTestCase {
    override func setUpWithError() throws { continueAfterFailure = false }
    private func makeApp() -> XCUIApplication {
        let app = XCUIApplication()
        app.launchEnvironment["TJIPP_DISABLE_ICON_CHANGES"] = "1"
        return app
    }
    func testCardTurnsAndOlderProfileDoesNotInventAQRCode() {
        let app = makeApp(); app.launchArguments = ["--recovery-preview", "--ACTIVE"]; app.launch()
        let front = app.buttons["meeting.open"]
        XCTAssertTrue(front.waitForExistence(timeout: 5))
        // The text on the card is the only control for in-person use.
        XCTAssertEqual(front.label, "Vänd kortet för id-kontroll på plats")
        app.staticTexts["ENHETSBUNDET"].tap()
        XCTAssertFalse(app.buttons["meeting.close"].exists)
        XCTAssertFalse(app.images["meeting.qr"].exists)
        front.tap()
        let close = app.buttons["meeting.close"]
        XCTAssertTrue(close.waitForExistence(timeout: 5))
        XCTAssertFalse(app.images["meeting.qr"].exists)
        XCTAssertFalse(app.buttons["meeting.share"].exists)
        close.tap()
        XCTAssertTrue(front.waitForExistence(timeout: 5))
    }
    func testScannerLivesUnderLegitimeraAndRefreshUnderSettings() {
        let app = makeApp()
        app.launchArguments = ["--recovery-preview", "--ACTIVE"]
        app.launch()
        XCTAssertTrue(app.buttons["meeting.open"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["Skanna QR-kod"].exists)
        XCTAssertFalse(app.buttons["home.guide"].exists)
        XCTAssertFalse(app.buttons["Hämta ID-status"].exists)
        XCTAssertFalse(app.buttons["Hämta status"].exists)
        app.buttons["Legitimera"].tap()
        let button = app.buttons["requests.scan"]
        XCTAssertTrue(button.waitForExistence(timeout: 5))
        XCTAssertEqual(button.label, "Skanna QR-kod")
        XCTAssertFalse(app.buttons["meeting.open"].exists)
        XCTAssertFalse(app.buttons["Hämta ID-status"].exists)
        button.tap()
        let cancel = app.buttons["scanner.cancel"]
        XCTAssertTrue(cancel.waitForExistence(timeout: 5), app.debugDescription)
        XCTAssertFalse(app.images["meeting.qr"].exists)
        XCTAssertFalse(app.buttons["approval.approve"].exists)
        cancel.tap()
        XCTAssertTrue(button.waitForExistence(timeout: 5))
        app.buttons["Inställningar"].tap()
        XCTAssertTrue(app.buttons["settings.refresh"].waitForExistence(timeout: 5))
    }

    func testChoosingSecondNameUpdatesGreetingAndFront() {
        let app = makeApp()
        app.launchArguments = ["--design-preview", "--multiple-names"]
        app.launch()
        XCTAssertEqual(app.staticTexts["home.greeting"].label, "Hej!")
        app.buttons["Inställningar"].tap()
        app.buttons["settings.name"].tap()
        let choice = app.buttons["name.choice.1"]
        XCTAssertTrue(choice.waitForExistence(timeout: 5))
        choice.tap()
        XCTAssertTrue(app.buttons["settings.name"].waitForExistence(timeout: 5))
        app.buttons["Mitt ID"].tap()
        XCTAssertEqual(app.staticTexts["home.greeting"].label, "Hej, Mia!")
        XCTAssertEqual(app.staticTexts["card.name"].label, "Mia Lind")
    }

    func testTermsAreAvailableBeforeUnlock() {
        let app = makeApp()
        app.launch()
        app.buttons["Inställningar"].tap()
        let terms = app.buttons["Användarvillkor"]
        for _ in 0..<6 { if terms.isHittable { break }; app.swipeUp() }
        terms.tap()
        XCTAssertTrue(app.navigationBars["Användarvillkor"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["Dina samtycken"].exists)
    }
    func testScannedCodeIsReplacedByRecipientAndExplicitChoice() {
        let app = makeApp(); app.launchArguments = ["--meeting-preview"]; app.launch()
        XCTAssertTrue(app.images["meeting.qr"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["meeting.share"].exists)
        let qr = XCTAttachment(screenshot: app.screenshot())
        qr.name = "Tjipp-QR-test"; qr.lifetime = .keepAlways; add(qr)
        app.buttons["meeting.check"].tap()
        XCTAssertTrue(app.staticTexts["Testkontoret"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.images["meeting.qr"].exists)
        let code = app.descendants(matching: .any)["approval.code"].firstMatch
        XCTAssertEqual(code.value as? String, "0, 1, 2, 3, 4, 5")
        XCTAssertTrue(app.buttons["meeting.share"].exists)
        XCTAssertTrue(app.buttons["Avbryt"].exists)
        let confirmation = XCTAttachment(screenshot: app.screenshot())
        confirmation.name = "Tjipp-kontrollkod-test"; confirmation.lifetime = .keepAlways; add(confirmation)
    }
    func testExpiredMeetingHidesBothCodeAndApproval() {
        let app = makeApp(); app.launchArguments = ["--meeting-preview", "--expired"]; app.launch()
        XCTAssertTrue(app.staticTexts["meeting.expired"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.images["meeting.qr"].exists)
        XCTAssertFalse(app.buttons["meeting.share"].exists)
    }
    func testPublicAppHasNoDeveloperConnectionOrDisplayCardControls() {
        let app = makeApp(); app.launchArguments = ["--recovery-preview", "--ACTIVE"]; app.launch()
        XCTAssertTrue(app.staticTexts["card.validThrough"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["card.validThrough"].label.hasPrefix("Giltigt till och med "))
        app.buttons["Inställningar"].tap()
        XCTAssertTrue(app.buttons["settings.refresh"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["settings.switchEnvironment"].exists)
        XCTAssertFalse(app.buttons["Anslutning"].exists)
        XCTAssertFalse(app.buttons["pilot.start"].exists)
        XCTAssertFalse(app.buttons["Prova ansiktskameran"].exists)
    }

    func testWaitingForHumanReviewHasNoIDCardScannerOrApproval() {
        let app = makeApp(); app.launchArguments = ["--recovery-preview", "--PENDING_REVIEW"]; app.launch()
        XCTAssertTrue(app.staticTexts["Väntar på granskning"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.staticTexts["card.name"].exists)
        XCTAssertFalse(app.buttons["meeting.open"].exists)
        app.buttons["Legitimera"].tap()
        XCTAssertFalse(app.buttons["requests.scan"].exists)
        XCTAssertFalse(app.buttons["approval.approve"].exists)
    }
    func testWaitingStatusKeepsRegistrationVisibleAndCanBeCancelled() {
        let app = makeApp(); app.launchArguments = ["--recovery-preview", "--waiting-status"]; app.launch()
        let resume = app.buttons["home.resumeRegistration"]
        XCTAssertTrue(resume.waitForExistence(timeout: 5))
        XCTAssertFalse(resume.isEnabled)
        let cancel = app.buttons["home.cancelStatus"]
        for _ in 0..<5 { if cancel.isHittable { break }; app.swipeUp() }
        XCTAssertTrue(cancel.isHittable); cancel.tap()
        XCTAssertTrue(resume.isEnabled)
        XCTAssertFalse(app.progressIndicators["home.progress"].exists)
        XCTAssertTrue(app.staticTexts["home.statusMessage"].exists)
    }
    func testYellowThemeAcrossEveryTabAndHelp() {
        let app = makeApp(); app.launchArguments = []; app.launch()
        app.buttons["Inställningar"].tap()
        let appearance = app.buttons["settings.appearance"]
        for _ in 0..<6 { if appearance.isHittable { break }; app.swipeUp() }
        appearance.tap()
        let yellow = app.buttons["appearance.color.sol"]
        for _ in 0..<6 { if yellow.isHittable { break }; app.swipeUp() }
        yellow.tap(); XCTAssertEqual(yellow.value as? String, "Vald")
        app.terminate(); app.launch()
        for tab in ["Mitt ID", "Legitimera", "Aktivitet", "Inställningar"] {
            app.buttons[tab].tap()
            if tab == "Mitt ID" {
                XCTAssertEqual(app.staticTexts["home.heading"].label, "Mitt ID")
                XCTAssertFalse(app.staticTexts["Ditt ID, nära till hands."].exists)
            }
            let screenshot = XCTAttachment(screenshot: app.screenshot())
            screenshot.name = "Tjipp-Sol-" + tab; screenshot.lifetime = .keepAlways; add(screenshot)
        }
        let privacy = app.buttons["Personuppgifter och säkerhet"]
        for _ in 0..<6 { if privacy.isHittable { break }; app.swipeUp() }
        privacy.tap()
        XCTAssertTrue(app.navigationBars["Integritet"].waitForExistence(timeout: 3))
        let screenshot = XCTAttachment(screenshot: app.screenshot())
        screenshot.name = "Tjipp-Sol-Integritet"; screenshot.lifetime = .keepAlways; add(screenshot)
        app.terminate(); app.launchArguments = ["--design-preview", "--dark"]; app.launch()
        for tab in ["Mitt ID", "Legitimera", "Aktivitet", "Inställningar"] {
            app.buttons[tab].tap()
            let screenshot = XCTAttachment(screenshot: app.screenshot())
            screenshot.name = "Tjipp-Sol-mork-" + tab; screenshot.lifetime = .keepAlways; add(screenshot)
        }
    }
    func testLinkActionStaysAboveKeyboard() {
        let app = makeApp(); app.launchArguments = ["--design-preview"]; app.launch()
        app.buttons["Legitimera"].tap()
        let disclosure = app.buttons["Öppna en länk i stället"]
        for _ in 0..<5 { if disclosure.isHittable { break }; app.swipeUp() }
        disclosure.tap()
        let field = app.textFields["requests.link"]
        for _ in 0..<5 { if field.isHittable { break }; app.swipeUp() }
        field.tap()
        XCTAssertTrue(app.keyboards.firstMatch.waitForExistence(timeout: 5))
        let visible = app.buttons.matching(NSPredicate(format: "label == %@", "Öppna begäran")).allElementsBoundByIndex.filter { $0.isHittable }
        XCTAssertFalse(visible.isEmpty)
        XCTAssertTrue(visible.contains { $0.frame.maxY <= app.keyboards.firstMatch.frame.minY })
    }
    func testDarkAppearanceAndLargestTextHaveReadableHome() {
        for arguments in [["--dark"], ["--largest-text"]] {
            let app = makeApp(); app.launchArguments = ["--design-preview"] + arguments; app.launch()
            XCTAssertTrue(app.staticTexts["home.greeting"].waitForExistence(timeout: 5))
            XCTAssertLessThanOrEqual(app.staticTexts["home.greeting"].frame.maxX, app.frame.maxX)
            let image = XCTAttachment(screenshot: app.screenshot())
            image.name = arguments[0] == "--dark" ? "Tjipp-home-dark" : "Tjipp-home-large-text"
            image.lifetime = .keepAlways; add(image)
        }
    }
    func testSigningCodeKeepsBothActionsAboveKeyboard() {
        let app = makeApp(); app.launchArguments = ["--approval-preview", "--sign", "--pin"]; app.launch()
        XCTAssertEqual(app.staticTexts["approval.heading"].label, "Skriv under med säkerhetskod")
        XCTAssertTrue(app.staticTexts["approval.signMessage"].exists)
        let field = app.secureTextFields["approval.securityCode"]
        for _ in 0..<8 { if field.isHittable { break }; app.swipeUp() }
        XCTAssertTrue(field.isHittable); field.tap(); field.typeText("628401")
        XCTAssertTrue(app.keyboards.firstMatch.waitForExistence(timeout: 5))
        let approve = app.buttons["approval.approve"], reject = app.buttons["approval.reject"]
        XCTAssertTrue(approve.isEnabled); XCTAssertTrue(reject.isEnabled)
        for button in [approve, reject] {
            XCTAssertTrue(button.isHittable)
            XCTAssertLessThanOrEqual(button.frame.maxY, app.keyboards.firstMatch.frame.minY)
        }
        let image = XCTAttachment(screenshot: app.screenshot()); image.name = "Tjipp-signing-keyboard"; image.lifetime = .keepAlways; add(image)
        app.buttons["Klart"].tap()
        XCTAssertFalse(app.keyboards.firstMatch.exists)
        // No decision is sent from this synthetic layout test.
    }
    func testAppearanceChoicesPersistAndHaveAllEightLogos() {
        let app = makeApp(); app.launchArguments = []; app.launch()
        app.buttons["Inställningar"].tap()
        app.buttons["settings.appearance"].tap()
        for color in ["hav", "skog", "aprikos", "lera", "sol", "lavendel", "ros", "grafit"] {
            let option = app.buttons["appearance.color.\(color)"]
            for _ in 0..<4 { if option.isHittable { break }; app.swipeUp() }
            XCTAssertTrue(option.isHittable); option.tap()
            XCTAssertEqual(option.value as? String, "Vald")
        }
        let pattern = app.buttons["appearance.pattern.dunes"]
        for _ in 0..<5 { if pattern.isHittable { break }; app.swipeUp() }
        pattern.tap(); XCTAssertEqual(pattern.value as? String, "Valt")
        app.terminate(); app.launch()
        app.buttons["Inställningar"].tap(); app.buttons["settings.appearance"].tap()
        XCTAssertEqual(app.buttons["appearance.color.grafit"].value as? String, "Vald")
        for _ in 0..<5 { if pattern.isHittable { break }; app.swipeUp() }
        XCTAssertEqual(pattern.value as? String, "Valt")
        let image = XCTAttachment(screenshot: app.screenshot()); image.name = "Tjipp-patterns"; image.lifetime = .keepAlways; add(image)
    }
    func testGreetingUsesUnlockedIdentityAndClearsWhenLocked() {
        let app = makeApp(); app.launchArguments = ["--design-preview"]; app.launch()
        XCTAssertTrue(app.staticTexts["home.greeting"].waitForExistence(timeout: 5))
        XCTAssertEqual(app.staticTexts["home.greeting"].label, "Hej, Alex!")
        let image = XCTAttachment(screenshot: app.screenshot()); image.name = "Tjipp-home-example"; image.lifetime = .keepAlways; add(image)
        app.buttons["Inställningar"].tap(); app.buttons["Lås appen"].tap()
        app.buttons["Mitt ID"].tap()
        XCTAssertFalse(app.staticTexts["Hej, Alex!"].exists)
        XCTAssertFalse(app.staticTexts["Alex Lind"].exists)
    }
    func testSecurityCodeSaveStaysAboveKeyboard() {
        let app = makeApp(); app.launchArguments = ["--usability-preview"]; app.launch()
        app.buttons["Säkerhetskod"].tap()
        let field = app.secureTextFields["Upprepa koden"]
        for _ in 0..<5 { if field.isHittable { break }; app.swipeUp() }
        field.tap()
        XCTAssertTrue(app.keyboards.firstMatch.waitForExistence(timeout: 5))
        let save = app.buttons["Spara säkerhetskod"]
        XCTAssertTrue(save.isHittable)
        XCTAssertLessThanOrEqual(save.frame.maxY, app.keyboards.firstMatch.frame.minY)
    }
    func testFailedStatusOffersRegistrationButRequiresCurrentNotice() {
        let app = makeApp(); app.launchArguments = ["--recovery-preview"]; app.launch()
        let resume = app.buttons["home.resumeRegistration"]
        XCTAssertTrue(resume.waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["home.statusMessage"].exists)
        for _ in 0..<5 { if resume.isHittable { break }; app.swipeUp() }
        resume.tap()
        XCTAssertTrue(app.buttons["Hämta information inför registrering"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.textFields["enrollment.number"].exists)
        app.buttons["Stäng"].firstMatch.tap()
        XCTAssertTrue(resume.waitForExistence(timeout: 5))
    }
    func testExpiredKeyMustBeRevokedBeforeRemoval() {
        let app = makeApp(); app.launchArguments = ["--recovery-preview", "--EXPIRED"]; app.launch()
        app.buttons["Inställningar"].tap()
        for _ in 0..<3 { app.swipeUp() }
        XCTAssertTrue(app.buttons["Spärra mitt ID"].exists)
        XCTAssertFalse(app.buttons["settings.forgetCredential"].exists)
        XCTAssertFalse(app.buttons["home.resumeRegistration"].exists)
    }
    func testConfirmedRevocationAndRemovalReturnToRegistration() {
        let app = makeApp(); app.launchArguments = ["--recovery-preview", "--confirmed-revocation"]; app.launch()
        app.buttons["Inställningar"].tap()
        let forget = app.buttons["settings.forgetCredential"]
        for _ in 0..<5 { if forget.isHittable { break }; app.swipeUp() }
        XCTAssertTrue(forget.isHittable); forget.tap()
        app.buttons["Ta bort nyckeln"].tap()
        XCTAssertTrue(app.buttons["home.register"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["home.register"].isEnabled)
        XCTAssertFalse(app.staticTexts["home.statusMessage"].exists)
    }
    func testRejectIsVisibleWithoutScrollingForEveryRequestKind() {
        for variant in [[], ["--pin"], ["--sign"], ["--sign", "--pin"], ["--sign", "--pin", "--largest-text"]] as [[String]] {
            let app = makeApp(); app.launchArguments = ["--approval-preview"] + variant; app.launch()
            let reject = app.buttons[variant.contains("--sign") ? "Avböj underskrift" : "Neka begäran"]
            XCTAssertTrue(reject.waitForExistence(timeout: 5))
            // Accessibility can expose the button before the simulator draws its first frame.
            // Wait for interaction readiness without scrolling or changing the request.
            let ready = XCTNSPredicateExpectation(predicate: NSPredicate(format: "exists == true AND hittable == true"), object: reject)
            let result = XCTWaiter.wait(for: [ready], timeout: 10)
            if result != .completed {
                let screenshot = XCTAttachment(screenshot: app.screenshot())
                screenshot.name = "Approval refusal readiness failure"; screenshot.lifetime = .keepAlways; add(screenshot)
                let hierarchy = XCTAttachment(string: app.debugDescription)
                hierarchy.name = "Approval refusal hierarchy"; hierarchy.lifetime = .keepAlways; add(hierarchy)
            }
            XCTAssertEqual(result, .completed, "Reject must be visible before scrolling: \(variant)")
            XCTAssertTrue(reject.isEnabled)
            XCTAssertGreaterThanOrEqual(reject.frame.minY, app.frame.minY)
            XCTAssertLessThanOrEqual(reject.frame.maxY, app.frame.maxY)
            app.terminate()
        }
    }
    func testRejectRemainsVisibleWithKeyboardAndDoesNotRequireSecurityCode() {
        let app = makeApp(); app.launchArguments = ["--approval-preview", "--pin"]; app.launch()
        let field = app.secureTextFields["approval.securityCode"]
        for _ in 0..<6 { if field.isHittable { break }; app.swipeUp() }
        XCTAssertTrue(field.isHittable); field.tap()
        XCTAssertTrue(app.keyboards.firstMatch.waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["approval.approve"].isEnabled)
        let reject = app.buttons["Neka begäran"]
        XCTAssertTrue(reject.isHittable)
        XCTAssertTrue(reject.isEnabled)
        XCTAssertLessThanOrEqual(reject.frame.maxY, app.keyboards.firstMatch.frame.minY)
        XCTAssertTrue(app.buttons["approval.approve"].isHittable)
        XCTAssertLessThanOrEqual(app.buttons["approval.approve"].frame.maxY, app.keyboards.firstMatch.frame.minY)
    }
    func testExpiredRequestKeepsBothDecisionsDisabled() {
        let app = makeApp(); app.launchArguments = ["--approval-preview", "--expired"]; app.launch()
        let reject = app.buttons["Neka begäran"]
        XCTAssertTrue(reject.waitForExistence(timeout: 5))
        XCTAssertFalse(reject.isEnabled)
        XCTAssertFalse(app.buttons["approval.approve"].isEnabled)
    }
    func testCaptureGuideInstructionsProgressAndCorrection() {
        let app = makeApp(); app.launchArguments = ["--capture-guide-preview"]; app.launch()
        XCTAssertTrue(app.staticTexts["capture.instruction"].waitForExistence(timeout: 10))
        XCTAssertEqual(app.staticTexts["capture.instruction"].label, "Titta rakt mot kameran")
        XCTAssertTrue(app.staticTexts["capture.instruction"].isHittable)
        XCTAssertEqual(app.otherElements["capture.ring"].value as? String, "0 av 3 bilder tagna")
        app.buttons["capture.preview.next"].tap()
        XCTAssertEqual(app.staticTexts["capture.instruction"].label, "Vrid huvudet lite åt höger")
        XCTAssertTrue(app.staticTexts["capture.instruction"].isHittable)
        XCTAssertEqual(app.otherElements["capture.ring"].value as? String, "1 av 3 bilder tagna")
        let image = XCTAttachment(screenshot: app.screenshot()); image.name = "openID-capture-guide"; image.lifetime = .keepAlways; add(image)
        app.buttons["capture.preview.missing"].tap()
        XCTAssertEqual(app.staticTexts["capture.instruction"].label, "Placera ansiktet i ovalen")
        XCTAssertEqual(app.otherElements["capture.ring"].value as? String, "1 av 3 bilder tagna")
        app.buttons["capture.preview.next"].tap()
        XCTAssertEqual(app.staticTexts["capture.instruction"].label, "Vrid huvudet lite åt vänster")
        XCTAssertFalse(app.staticTexts["Verifierad"].exists)
        XCTAssertFalse(app.buttons["Godkänn"].exists)
    }
    func testPassportGuideInstructionAndSyntheticPreview() {
        let app = makeApp(); app.launchArguments = ["--passport-guide-preview"]; app.launch()
        let instruction = app.staticTexts["passport.instruction"]
        XCTAssertTrue(instruction.waitForExistence(timeout: 5))
        XCTAssertTrue(instruction.isHittable)
        XCTAssertLessThanOrEqual(instruction.frame.maxX, app.frame.maxX)
        let image = XCTAttachment(screenshot: app.screenshot()); image.name = "openID-passport-guide"; image.lifetime = .keepAlways; add(image)
        XCTAssertFalse(app.staticTexts["Verifierad"].exists)
    }
    func testControlCodePreservesLeadingZeroAtLargestTextSize() {
        let app = makeApp(); app.launchArguments = ["--usability-preview"]; app.launch()
        app.buttons["Kontrollkod med stor text"].tap()
        let code = app.descendants(matching: .any)["approval.code"].firstMatch
        XCTAssertTrue(code.waitForExistence(timeout: 5))
        XCTAssertEqual(code.value as? String, "0, 1, 2, 3, 4, 5")
        XCTAssertGreaterThanOrEqual(code.frame.minX, 0)
        XCTAssertLessThanOrEqual(code.frame.maxX, app.frame.maxX)
        let image = XCTAttachment(screenshot: app.screenshot()); image.name = "openID-large-control-code"; image.lifetime = .keepAlways; add(image)
    }
    func testLargestTextCameraInstructionIsOutsidePreviewAndReadable() {
        let app = makeApp(); app.launchArguments = ["--usability-preview"]; app.launch()
        app.buttons["Kameraguide med stor text"].tap()
        let instruction = app.staticTexts["capture.instruction"]
        for _ in 0..<5 { if instruction.isHittable { break }; app.swipeUp() }
        XCTAssertTrue(instruction.isHittable)
        XCTAssertEqual(instruction.label, "Vrid huvudet lite åt höger")
        XCTAssertLessThanOrEqual(instruction.frame.maxX, app.frame.maxX)
    }
    private func openDocumentForm() -> XCUIApplication {
        let app = makeApp(); app.launchArguments = ["--usability-preview"]; app.launch()
        app.buttons["Passformulär"].tap()
        XCTAssertFalse(app.textFields["enrollment.number"].exists)
        let terms = app.switches["enrollment.terms"]
        for _ in 0..<6 { if terms.isHittable { break }; app.swipeUp() }
        // iOS exposes the labelled row and its native switch separately.
        if terms.switches.count > 0 { terms.switches.firstMatch.tap() } else { terms.tap() }
        XCTAssertEqual(terms.value as? String, "1", app.debugDescription)
        XCTAssertFalse(app.textFields["enrollment.number"].exists)
        let biometrics = app.switches["enrollment.biometrics"]
        for _ in 0..<6 { if biometrics.isHittable { break }; app.swipeUp() }
        if biometrics.switches.count > 0 { biometrics.switches.firstMatch.tap() } else { biometrics.tap() }
        XCTAssertEqual(biometrics.value as? String, "1", app.debugDescription)
        return app
    }
    func testManualChoiceRequiresAnExplicitOptInAndDisablesAutomatedAnalysis() {
        let app = makeApp(); app.launchArguments = ["--usability-preview"]; app.launch()
        app.buttons["Passformulär"].tap()
        let terms = app.switches["enrollment.terms"]
        for _ in 0..<6 { if terms.isHittable { break }; app.swipeUp() }
        if terms.switches.count > 0 { terms.switches.firstMatch.tap() } else { terms.tap() }
        let manual = app.buttons["enrollment.manual"]
        for _ in 0..<6 { if manual.isHittable { break }; app.swipeUp() }
        XCTAssertEqual(manual.value as? String, "Inte vald")
        XCTAssertFalse(app.buttons["enrollment.read"].exists)
        let automatic = app.switches["enrollment.biometrics"]
        XCTAssertEqual(automatic.value as? String, "0")
        manual.tap()
        XCTAssertEqual(manual.value as? String, "Vald")
        XCTAssertEqual(automatic.value as? String, "0")
        XCTAssertTrue(app.buttons["enrollment.read"].waitForExistence(timeout: 3))
        XCTAssertFalse(app.switches["enrollment.meetingPortrait"].exists)
    }

    func testNationalIDChoiceShowsCardBackInstructionsAndUsesCardNumber() {
        let app = openDocumentForm()
        let choice = app.segmentedControls["enrollment.documentType"].buttons["Nationellt id-kort"]
        let read = app.buttons["enrollment.read"]
        XCTAssertTrue(choice.waitForExistence(timeout: 5))
        XCTAssertTrue(read.waitForExistence(timeout: 5))
        // XCTest can mark a segment as hittable under the bottom inset.
        // Scroll in small steps so the whole segment clears the fixed action bar.
        for _ in 0..<5 {
            if choice.frame.maxY < read.frame.minY && choice.isHittable { break }
            let start = app.coordinate(withNormalizedOffset: CGVector(dx: 0.4, dy: 0.68))
            let end = app.coordinate(withNormalizedOffset: CGVector(dx: 0.4, dy: 0.36))
            start.press(forDuration: 0.1, thenDragTo: end, withVelocity: .slow, thenHoldForDuration: 0.3)
        }
        XCTAssertLessThan(choice.frame.maxY, read.frame.minY, app.debugDescription)
        XCTAssertTrue(choice.isHittable, app.debugDescription)
        choice.tap()
        XCTAssertTrue(choice.isSelected, app.debugDescription)
        XCTAssertTrue(app.staticTexts["enrollment.idCardPrivacy"].waitForExistence(timeout: 5), app.debugDescription)
        XCTAssertFalse(app.switches["enrollment.meetingPortrait"].exists)
        XCTAssertTrue(app.buttons["Skanna id-kortets baksida"].exists)
        XCTAssertEqual(app.textFields["enrollment.number"].label, "Kortnummer")
        XCTAssertEqual(app.buttons["enrollment.read"].label, "Läs id-kortet")
    }
    func testPassportFieldsKeepLabelsAndExplainMissingDate() {
        let app = openDocumentForm()
        let number = app.textFields["enrollment.number"]
        for _ in 0..<5 { if number.isHittable { break }; app.swipeUp() }
        number.tap(); number.typeText("ABC123")
        XCTAssertTrue(app.staticTexts["Passnummer"].exists)
        XCTAssertTrue(app.buttons["enrollment.read"].isHittable)
        XCTAssertLessThanOrEqual(app.buttons["enrollment.read"].frame.maxY, app.keyboards.firstMatch.frame.minY)
        app.buttons["Klart"].tap()
        let preparation = app.buttons["Förbered dig innan du börjar"]
        for _ in 0..<5 { if preparation.isHittable { break }; app.swipeDown() }
        preparation.tap()
        XCTAssertFalse(app.buttons["enrollment.cameraPractice"].exists)
        XCTAssertEqual(number.value as? String, "ABC123")
        XCTAssertFalse(app.descendants(matching: .any)["enrollment.inputIssue"].firstMatch.exists)
        let read = app.buttons["enrollment.read"]
        for _ in 0..<5 { if read.isHittable { break }; app.swipeUp() }
        read.tap()
        XCTAssertTrue(app.descendants(matching: .any)["enrollment.inputIssue"].firstMatch.waitForExistence(timeout: 3))
        XCTAssertFalse(app.staticTexts["Ansluter säkert"].exists)
    }
    func testHomeAndScreenshot() {
        let app = makeApp(); app.launchArguments = []; app.launch()
        XCTAssertTrue(app.staticTexts["home.heading"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.buttons["home.unlock"].exists)
        XCTAssertFalse(app.staticTexts["home.betaHours"].exists)
        XCTAssertFalse(app.buttons["home.identify"].exists)
        XCTAssertFalse(app.buttons["meeting.open"].exists)
        let image = XCTAttachment(screenshot: app.screenshot()); image.name = "openID-home"; image.lifetime = .keepAlways; add(image)
    }
    #if targetEnvironment(simulator)
    func testStoreScreensWithoutPersonalData() {
        let app = makeApp()
        func capture(_ name: String, after element: XCUIElement) {
            XCTAssertTrue(element.waitForExistence(timeout: 10))
            XCTAssertTrue(element.isHittable)
            XCTAssertFalse(app.buttons["meeting.open"].exists)
            if app.staticTexts["card.name"].exists {
                XCTAssertEqual(app.staticTexts["card.name"].label, "Låst")
            }
            XCTAssertFalse(app.images["meeting.qr"].exists)
            XCTAssertFalse(app.alerts.firstMatch.exists)
            let image = XCTAttachment(screenshot: app.screenshot())
            image.name = "Tjipp-Store-" + name
            image.lifetime = .keepAlways
            add(image)
        }
        app.launchArguments = []
        app.launch()
        capture("01-Mitt-ID", after: app.buttons["home.unlock"])
        app.buttons["Inställningar"].tap()
        app.buttons["settings.appearance"].tap()
        capture("03-Utseende", after: app.buttons["appearance.color.hav"])
        app.terminate()

        // The simulator-only fixture has no identity, usable key or pending request.
        // Show only the scan action, never an identity document or an actual code.
        app.launchArguments = ["--recovery-preview", "--ACTIVE"]
        app.launch()
        app.buttons["Legitimera"].tap()
        capture("02-Legitimera", after: app.buttons["requests.scan"])
    }
    #endif
    func testAllTabsShowSafeLockedStates() {
        let app = makeApp(); app.launchArguments = []; app.launch()
        XCTAssertTrue(app.staticTexts["home.heading"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.buttons["Legitimera"].waitForExistence(timeout: 5))
        app.buttons["Legitimera"].tap()
        XCTAssertTrue(app.staticTexts["Lås upp för att se dina begäranden."].exists)
        XCTAssertFalse(app.buttons["requests.scan"].exists)
        XCTAssertFalse(app.buttons["Godkänn"].exists)
        app.buttons["Aktivitet"].tap()
        XCTAssertTrue(app.staticTexts["Din aktivitet"].exists)
        XCTAssertTrue(app.buttons["Inställningar"].waitForExistence(timeout: 5))
        app.buttons["Inställningar"].tap()
        XCTAssertTrue(app.buttons["Lås upp Tjipp"].exists)
        XCTAssertFalse(app.buttons["Spärra mitt ID"].exists)
    }
    func testInstalledBuildCanBeIdentifiedWithoutUnlocking() {
        let app = makeApp(); app.launchArguments = []; app.launch()
        app.buttons["Inställningar"].tap()
        let version = app.descendants(matching: .any)["settings.version"].firstMatch
        for _ in 0..<4 { if version.isHittable { break }; app.swipeUp() }
        XCTAssertTrue(version.isHittable)
        XCTAssertNotNil((version.value as? String)?.range(of: #"^[0-9]+\.[0-9]+\.[0-9]+ \([0-9]+\)$"#, options: .regularExpression))
    }
    func testGuideIsReachableWithoutBiometricPermission() {
        let app = makeApp(); app.launchArguments = []; app.launch()
        app.swipeUp()
        app.buttons["home.guide"].tap()
        XCTAssertTrue(app.navigationBars["Så fungerar det"].waitForExistence(timeout: 3))
        app.buttons["Klart"].tap()
        XCTAssertTrue(app.buttons["home.unlock"].exists)
    }
    func testPrivacyIsAvailableWhileLocked() {
        let app = makeApp(); app.launchArguments = []; app.launch()
        XCTAssertTrue(app.buttons["Inställningar"].waitForExistence(timeout: 5))
        app.buttons["Inställningar"].tap()
        let privacy = app.buttons["Personuppgifter och säkerhet"]
        for _ in 0..<6 { if privacy.isHittable { break }; app.swipeUp() }
        privacy.tap()
        XCTAssertTrue(app.navigationBars["Integritet"].waitForExistence(timeout: 3))
        XCTAssertFalse(app.buttons["Återaktivera"].exists)
    }
}
