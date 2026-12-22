import Foundation

enum PassportAccessKey {
    enum Field: Hashable {
        case number, birth, expiry
        func instruction(for document: EnrollmentDocument) -> String {
            switch self {
            case .number: return document == .nationalID
                ? "Skriv kortnumret med åtta eller nio bokstäver eller siffror. Använd numret på framsidan, inte CAN-koden."
                : "Skriv passnumret med högst nio bokstäver eller siffror, utan mellanslag."
            case .birth: return "Skriv födelsedatum med sex siffror: år, månad, dag. Exempel: 900516 för 16 maj 1990."
            case .expiry: return "Skriv sista giltighetsdag med sex siffror: år, månad, dag. Exempel: 300516 för 16 maj 2030."
            }
        }
    }
    static func invalidField(documentNumber: String, birth: String, expiry: String, document: EnrollmentDocument = .passport) -> Field? {
        let pattern = document == .nationalID ? "^[a-zA-Z0-9]{8,9}\\z" : "^[a-zA-Z0-9]+<*\\z"
        if documentNumber.count > 9 || documentNumber.range(of: pattern, options: .regularExpression) == nil { return .number }
        if !PassportMRZ.validDate(birth) { return .birth }
        if !PassportMRZ.validDate(expiry) { return .expiry }
        return nil
    }
    static func encode(documentNumber: String, birth: String, expiry: String, document: EnrollmentDocument = .passport) throws -> String {
        guard invalidField(documentNumber: documentNumber, birth: birth, expiry: expiry, document: document) == nil else { throw WalletError.rejected }
        let number = documentNumber.uppercased()
        // ICAO MRZ check digits are format checks, not cryptographic authentication.
        // Adapted from AndyQ/NFCPassportReader's MIT-licensed PassportUtils.
        func checked(_ value: String) -> String {
            let alphabet = Array("0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ")
            let values = value.enumerated().map { index, character in
                (alphabet.firstIndex(of: character) ?? 0) * [7, 3, 1][index % 3]
            }
            return value + String(values.reduce(0, +) % 10)
        }
        return checked(number + String(repeating: "<", count: 9 - number.count)) + checked(birth) + checked(expiry)
    }
}
