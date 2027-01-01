import XCTest
@testable import PassportCapture

final class ChipRelayTests: XCTestCase {
    private func message(_ bytes: [UInt8], sequence: Any = 0) -> [String: Any] {
        ["type": "command", "sequence": sequence, "command": Data(bytes).base64EncodedString()]
    }
    func testReadOnlyProtocolCommands() throws {
        for instruction: UInt8 in [0xA4, 0xB0, 0x22, 0x86, 0xC0] {
            XCTAssertEqual(try ChipRelayCommand(message([0, instruction, 0, 0]), expectedSequence: 0).bytes[1], instruction)
        }
        _ = try ChipRelayCommand(message([0, 0xA4, 2, 0x0C, 2, 0x01, 0x0E]), expectedSequence: 0)
    }
    func testWriteAndUnrecognizedInstructionsAreRejected() {
        for instruction: UInt8 in [0xD0, 0xD6, 0xDA, 0xE0, 0xE4, 0x20, 0x24, 0x2C] {
            XCTAssertThrowsError(try ChipRelayCommand(message([0, instruction, 0, 0]), expectedSequence: 0))
        }
        XCTAssertThrowsError(try ChipRelayCommand(message([0x80, 0xA4, 0, 0]), expectedSequence: 0))
    }
    func testSequenceReplayAndLimitAreRejected() {
        XCTAssertThrowsError(try ChipRelayCommand(message([0, 0xA4, 0, 0]), expectedSequence: 1))
        XCTAssertThrowsError(try ChipRelayCommand(message([0, 0xA4, 0, 0], sequence: 128), expectedSequence: 128))
        XCTAssertThrowsError(try ChipRelayCommand(message([0, 0xA4, 0, 0], sequence: true), expectedSequence: 1))
        XCTAssertThrowsError(try ChipRelayCommand(message([0, 0xA4, 0, 0], sequence: 0.5), expectedSequence: 0))
    }
    func testMalformedAndExtendedAPDUsAreRejected() {
        for bytes: [UInt8] in [[], [0, 0xA4], [0, 0xA4, 0, 0, 3, 1], [0, 0xA4, 0, 0, 0, 1, 0]] {
            XCTAssertThrowsError(try ChipRelayCommand(message(bytes), expectedSequence: 0))
        }
        XCTAssertThrowsError(try ChipRelayCommand(message(Array(repeating: 0, count: 262)), expectedSequence: 0))
    }
    func testClientSuccessIsNotACommand() {
        XCTAssertThrowsError(try ChipRelayCommand(["type": "verified", "chipAuthentication": true], expectedSequence: 0))
        XCTAssertThrowsError(try ChipRelayCommand(["type": "command", "sequence": 0, "command": "!"], expectedSequence: 0))
    }
    func testTheSignedMethodControlsCaptureAndExactlyThreeFramesAreRequired() throws {
        var message: [String: Any] = ["id": "session", "type": "verified", "nonce": String(repeating: "x", count: 43),
                                      "frameCount": 3, "poses": ["left", "front", "right"]]
        let automatic = try ChipCapturePlan(message, expectedID: "session", review: .automatic)
        XCTAssertThrowsError(try ChipCapturePlan(message, expectedID: "session", review: .manual))
        message["manualReview"] = true
        XCTAssertThrowsError(try ChipCapturePlan(message, expectedID: "session", review: .automatic))
        XCTAssertThrowsError(try ChipCapturePlan(message, expectedID: "other", review: .manual))
        let manual = try ChipCapturePlan(message, expectedID: "session", review: .manual)
        XCTAssertEqual(manual.poses, [.opposite, .front, .side])
        XCTAssertThrowsError(try manual.finishBytes(frames: []))
        XCTAssertThrowsError(try manual.finishBytes(frames: [Data([1]), Data(), Data([3])]))
        let frames = [Data([1]), Data([2]), Data([3])]
        let bytes = try manual.finishBytes(frames: frames)
        XCTAssertEqual(bytes, try automatic.finishBytes(frames: frames))
        let value = try XCTUnwrap(JSONSerialization.jsonObject(with: bytes) as? [String: Any])
        XCTAssertEqual(Set(value.keys), ["id", "nonce", "frames"])
        XCTAssertEqual(value["frames"] as? [String], ["AQ==", "Ag==", "Aw=="])
        message["poses"] = []
        message["frameCount"] = 0
        XCTAssertThrowsError(try ChipCapturePlan(message, expectedID: "session", review: .manual))
    }
}
