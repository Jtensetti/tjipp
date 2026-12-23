import XCTest
@testable import PassportCapture

final class PassportMRZTests: XCTestCase {
    // Swedish public SPECIMEN cards, PRADO SWE-BO-04001 and SWE-BO-03002.
    private let frontRow = "I<SWEXA00000023198208212384<<<"
    private let dataRow = "8208215F2701013SWE<<<<<<<<<<<2"
    private let nameRow = "SPECIMEN<<SVEA".padding(toLength: 30, withPad: "<", startingAt: 0)

    func testSwedishCardBackToChipAndOriginalEightDigitNumber() throws {
        for (first, second, number, expiry, key) in [
            (frontRow, dataRow, "XA0000002", "270101", "XA0000002382082152701013"),
            ("I<SWE59000002<8198208212384<<<", "8208215F2607090SWE<<<<<<<<<<<2", "59000002", "260709", "59000002<882082152607090")
        ] {
            let value = try XCTUnwrap(PassportMRZ.parse("\(first)\n\(second)\n\(nameRow)"))
            XCTAssertEqual(value, PassportMRZ(documentNumber: number, birth: "820821", expiry: expiry, document: .nationalID))
            XCTAssertEqual(PassportMRZ.parse("\(second)\n  \(first) \n\(first)"), value)
            XCTAssertEqual(try PassportAccessKey.encode(documentNumber: value.documentNumber, birth: value.birth,
                                                        expiry: value.expiry, document: value.document), key)
            let chip = first + second + nameRow
            XCTAssertTrue(value.document.matchesChip(mrz: chip, accessKey: key))
            XCTAssertFalse(EnrollmentDocument.passport.matchesChip(mrz: chip, accessKey: key))
            XCTAssertFalse(value.document.matchesChip(mrz: String(chip.dropLast()), accessKey: key))
            XCTAssertFalse(value.document.matchesChip(mrz: chip, accessKey: key + "0"))
            XCTAssertFalse(value.document.matchesChip(mrz: chip.replacingOccurrences(of: "2384", with: "2385"), accessKey: key))
        }
    }

    func testSwedishCardRejectsUnsupportedMixedAndCorruptRows() {
        let rows = frontRow + "\n" + dataRow
        XCTAssertNil(PassportMRZ.parse(frontRow))
        XCTAssertNil(PassportMRZ.parse(dataRow))
        XCTAssertNil(PassportMRZ.parse(rows + "\n" + line()))
        XCTAssertNil(PassportMRZ.parse(rows + "\nI<SWE59000002<8198208212384<<<"))
        XCTAssertNil(PassportMRZ.parse(rows + "\n8208215F2607090SWE<<<<<<<<<<<2"))
        for (before, after) in [("I<SWE", "I<NOR"), ("I<SWE", "IDSWE"), ("3SWE", "3FIN"),
                                ("02319", "02419"), ("215F", "214F"), ("13SWE", "14SWE"),
                                ("2384", "2385"), ("<2", "<1"), ("8208215", "82O8215")] {
            let changed = rows.replacingOccurrences(of: before, with: after)
            XCTAssertNotEqual(changed, rows)
            XCTAssertNil(PassportMRZ.parse(changed))
        }
    }

    func testPassportDG1StillMatchesPassportOnly() throws {
        let passport = "P<UTO".padding(toLength: 44, withPad: "<", startingAt: 0) + line()
        let key = try PassportAccessKey.encode(documentNumber: "TEST12345", birth: "900215", expiry: "300215")
        XCTAssertTrue(EnrollmentDocument.passport.matchesChip(mrz: passport, accessKey: key))
        XCTAssertFalse(EnrollmentDocument.nationalID.matchesChip(mrz: passport, accessKey: key))
    }

    private func line(number: String = "TEST12345", birth: String = "900215", expiry: String = "300215") -> String {
        func digit(_ value: String) -> String {
            let alphabet = Array("0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ")
            return String(value.enumerated().reduce(0) { $0 + (alphabet.firstIndex(of: $1.element) ?? 0) * [7, 3, 1][$1.offset % 3] } % 10)
        }
        let first = number + digit(number)
        let born = birth + digit(birth)
        let end = expiry + digit(expiry) + String(repeating: "<", count: 14) + "0"
        return first + "UTO" + born + "<" + end + digit(first + born + end)
    }
    func testReadsSyntheticTD3Line() {
        let result = PassportMRZ.parse("P<UTOEXAMPLE<<TEST<<<<<<<<<<<<<<<<<<<<<<<<<<<\n" + line())
        XCTAssertEqual(result, PassportMRZ(documentNumber: "TEST12345", birth: "900215", expiry: "300215"))
    }
    func testRejectsChangedCheckDigit() {
        var value = Array(line()); value[9] = value[9] == "0" ? "1" : "0"
        XCTAssertNil(PassportMRZ.parse(String(value)))
    }
    func testRejectsInvalidCalendarDateEvenWithValidChecksum() {
        XCTAssertNil(PassportMRZ.parse(line(birth: "900230")))
    }
    func testRejectsAmbiguousPassports() {
        XCTAssertNil(PassportMRZ.parse(line() + "\n" + line(number: "TEST54321")))
    }
    func testRejectsPartialTextAndOCRSubstitutions() {
        XCTAssertNil(PassportMRZ.parse(String(line().dropLast())))
        XCTAssertNil(PassportMRZ.parse(line().replacingOccurrences(of: "900215", with: "9OO215")))
    }
    func testAllowsWhitespaceAndDuplicateRecognition() {
        XCTAssertNotNil(PassportMRZ.parse("  " + line() + "  \n" + line()))
    }
}
