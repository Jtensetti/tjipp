import Foundation

enum EnrollmentDocument: Hashable {
    case passport, nationalID

    var noun: String { self == .nationalID ? "id-kortet" : "passet" }
    var numberLabel: String { self == .nationalID ? "Kortnummer" : "Passnummer" }

    // Check the user's choice and the NFC access fields before sending the
    // original data groups. Only the server can authenticate the document.
    func matchesChip(mrz: String, accessKey: String) -> Bool {
        guard mrz.range(of: "^[A-Z0-9<]+\\z", options: .regularExpression) != nil else { return false }
        let chars = Array(mrz)
        func part(_ range: Range<Int>) -> String { String(chars[range]) }
        switch self {
        case .passport:
            guard chars.count == 88, mrz.hasPrefix("P") else { return false }
            return part(44..<54) + part(57..<64) + part(65..<72) == accessKey
        case .nationalID:
            guard chars.count == 90,
                  PassportMRZ.parseCardRows(part(0..<30), part(30..<60)) != nil,
                  part(60..<90).range(of: "^[A-Z<]+$", options: .regularExpression) != nil else { return false }
            return part(5..<15) + part(30..<37) + part(38..<45) == accessKey
        }
    }
}

/// Camera text is an input aid only. Authenticity is checked from the signed chip data.
struct PassportMRZ: Equatable {
    let documentNumber: String
    let birth: String
    let expiry: String
    var document: EnrollmentDocument = .passport

    static func parse(_ text: String) -> PassportMRZ? {
        let lines = Set(text.uppercased().components(separatedBy: .newlines).map {
            $0.filter { !$0.isWhitespace }
        })
        let card = parseSwedishID(lines)
        let candidates = lines.filter { $0.count == 44 && $0.range(of: "^[A-Z0-9<]+$", options: .regularExpression) != nil }
        var found = card
        for line in candidates {
            let chars = Array(line)
            func part(_ range: Range<Int>) -> String { String(chars[range]) }
            let number = part(0..<9), birth = part(13..<19), expiry = part(21..<27)
            guard part(10..<13).range(of: "^[A-Z<]{3}$", options: .regularExpression) != nil,
                  ["M", "F", "<"].contains(String(chars[20])),
                  validDate(birth), validDate(expiry),
                  check(number, chars[9]), check(birth, chars[19]), check(expiry, chars[27]),
                  check(part(0..<10) + part(13..<20) + part(21..<43), chars[43]),
                  !number.replacingOccurrences(of: "<", with: "").isEmpty else { continue }
            // Extended document numbers need a different MRZ profile; keep manual input available.
            let trimmed = String(number.prefix { $0 != "<" })
            guard number == trimmed + String(repeating: "<", count: 9 - trimmed.count) else { continue }
            guard found == nil else { return nil }
            found = PassportMRZ(documentNumber: trimmed, birth: birth, expiry: expiry)
        }
        return found
    }

    // ICAO 9303 TD1. Vision can deliver rows out of order. Never try combinations
    // from multiple cards. Only the first two rows contribute to the access key.
    private static func parseSwedishID(_ lines: Set<String>) -> PassportMRZ? {
        let rows = lines.filter { $0.count == 30 }
        let first = rows.filter { $0.hasPrefix("I<SWE") }
        let second = rows.filter { $0.first?.isNumber == true && $0.dropFirst(15).hasPrefix("SWE") }
        guard first.count == 1, second.count == 1, let a = first.first, let b = second.first else { return nil }
        return parseCardRows(a, b)
    }

    fileprivate static func parseCardRows(_ a: String, _ b: String) -> PassportMRZ? {
        guard a.range(of: "^I<SWE[A-Z0-9]{8}[A-Z0-9<][0-9](?:[0-9]{12}<<<|<{15})\\z", options: .regularExpression) != nil,
              b.range(of: "^[0-9]{7}[MFX<][0-9]{7}SWE<{11}[0-9]\\z", options: .regularExpression) != nil else { return nil }
        let x = Array(a), y = Array(b)
        let number = String(x[5..<14]), birth = String(y[0..<6]), expiry = String(y[8..<14])
        let composite = String(x[5..<30]) + String(y[0..<7]) + String(y[8..<15]) + String(y[18..<29])
        guard validDate(birth), validDate(expiry),
              check(number, x[14]), check(birth, y[6]), check(expiry, y[14]),
              check(composite, y[29]) else { return nil }
        return PassportMRZ(documentNumber: String(number.prefix { $0 != "<" }), birth: birth,
                           expiry: expiry, document: .nationalID)
    }

    static func validDate(_ value: String) -> Bool {
        guard value.range(of: "^[0-9]{6}\\z", options: .regularExpression) != nil else { return false }
        let a = Array(value)
        let y = 2000 + Int(String(a[0..<2]))!, m = Int(String(a[2..<4]))!, d = Int(String(a[4..<6]))!
        let calendar = Calendar(identifier: .gregorian)
        let components = DateComponents(year: y, month: m, day: d)
        guard let date = calendar.date(from: components) else { return false }
        return calendar.dateComponents([.year, .month, .day], from: date) == components
    }

    private static func check(_ value: String, _ digit: Character) -> Bool {
        let alphabet = Array("0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ")
        let sum = value.enumerated().reduce(0) { total, item in
            total + (alphabet.firstIndex(of: item.element) ?? 0) * [7, 3, 1][item.offset % 3]
        }
        return String(sum % 10) == String(digit)
    }
}
