import XCTest
@testable import PassportCapture

final class PassportAccessKeyTests: XCTestCase {
    func testNationalIDManualEntryRejectsCANFillersAndImpossibleDates() throws {
        XCTAssertEqual(try PassportAccessKey.encode(documentNumber: "xa0000002", birth: "820821", expiry: "270101", document: .nationalID),
                       "XA0000002382082152701013")
        for number in ["123456", "1234567", "59000002<", "XA00000023", "XA0000002\n"] {
            XCTAssertThrowsError(try PassportAccessKey.encode(documentNumber: number, birth: "820821", expiry: "270101", document: .nationalID))
        }
        XCTAssertEqual(PassportAccessKey.invalidField(documentNumber: "XA0000002", birth: "820229", expiry: "270101", document: .nationalID), .birth)
        XCTAssertEqual(PassportAccessKey.invalidField(documentNumber: "XA0000002", birth: "820821", expiry: "270431", document: .nationalID), .expiry)
    }
    func testFirstInvalidFieldMatchesNFCValidation() {
        let cases: [(String, String, String, PassportAccessKey.Field?)] = [
            ("", "", "", .number), ("ABC123", "", "", .birth),
            ("ABC123", "900516", "20300516", .expiry), ("ABC123", "900516", "300516", nil),
            ("ABC123\n", "900516", "300516", .number)
        ]
        for (number, birth, expiry, expected) in cases {
            XCTAssertEqual(PassportAccessKey.invalidField(documentNumber: number, birth: birth, expiry: expiry), expected)
            XCTAssertEqual((try? PassportAccessKey.encode(documentNumber: number, birth: birth, expiry: expiry)) != nil, expected == nil)
        }
    }
    func testICAOSampleAccessKey() throws {
        XCTAssertEqual(try PassportAccessKey.encode(documentNumber: "L898902C3", birth: "740812", expiry: "120415"),
                       "L898902C3674081221204159")
    }
    func testPastedNewlineCannotReachPaddingOrNFC() {
        for suffix in ["\n", "\r", "\r\n", "\u{2028}"] {
            XCTAssertThrowsError(try PassportAccessKey.encode(documentNumber: "L898902C3" + suffix, birth: "740812", expiry: "120415"))
            XCTAssertThrowsError(try PassportAccessKey.encode(documentNumber: "L898902C3", birth: "740812" + suffix, expiry: "120415"))
            XCTAssertThrowsError(try PassportAccessKey.encode(documentNumber: "L898902C3", birth: "740812", expiry: "120415" + suffix))
        }
    }
    func testInvalidDocumentNumbersAndDatesAreRejected() {
        for number in ["", "1234567890", "L8989 2C3", "Å898902C3", "<script>"] {
            XCTAssertThrowsError(try PassportAccessKey.encode(documentNumber: number, birth: "740812", expiry: "120415"))
        }
        for date in ["74081", "7408120", "74O812", "７４０８１２"] {
            XCTAssertThrowsError(try PassportAccessKey.encode(documentNumber: "L898902C3", birth: date, expiry: "120415"))
        }
    }
}
