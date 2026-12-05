import Foundation
import Testing
@testable import PlayerCore

struct GoogleDriveTests {
    @Test func listingKeepsTheNewestOfEachName() {
        let json = """
            {"files":[
              {"id":"b","name":"progress-TV.json","md5Checksum":"m2","modifiedTime":"2026-12-06T10:00:00Z"},
              {"id":"a","name":"progress-TV.json","md5Checksum":"m1","modifiedTime":"2026-12-05T10:00:00Z"},
              {"id":"c","name":"progress-MAC.json","modifiedTime":"2026-12-04T10:00:00Z","size":"42"}
            ]}
            """
        #expect(GoogleDriveFolder.parseList(Data(json.utf8)) == [
            .init(id: "b", name: "progress-TV.json", tag: "m2"),
            .init(id: "c", name: "progress-MAC.json", tag: "2026-12-04T10:00:00Z/42"),
        ])
        #expect(GoogleDriveFolder.parseList(Data("{}".utf8)).isEmpty)
    }

    @Test func newFilesGoInTheSyncFolder() throws {
        let (body, type) = GoogleDriveFolder.multipart(name: "progress-MAC.json", data: Data(#"{"records":[]}"#.utf8), parent: "folder1")
        #expect(type.hasPrefix("multipart/related; boundary="))
        let boundary = String(type.split(separator: "=").last!)
        let parts = String(decoding: body, as: UTF8.self).components(separatedBy: "--" + boundary)
        #expect(parts.count == 4)
        let meta = try #require(try JSONSerialization.jsonObject(
            with: Data(parts[1].components(separatedBy: "\r\n\r\n")[1].trimmingCharacters(in: .whitespacesAndNewlines).utf8)) as? [String: Any])
        #expect(meta["name"] as? String == "progress-MAC.json")
        #expect(meta["parents"] as? [String] == ["folder1"])
        #expect(parts[2].components(separatedBy: "\r\n\r\n")[1].trimmingCharacters(in: .whitespacesAndNewlines) == #"{"records":[]}"#)
        #expect(parts[3] == "--\r\n")
    }

    @Test func readsTheAccountsEmail() {
        let payload = Data(#"{"iss":"https://accounts.google.com","email":"me@example.com"}"#.utf8).base64EncodedString()
            .replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "")
        #expect(GoogleSignIn.email(inIDToken: "e30.\(payload).sig") == "me@example.com")
        #expect(GoogleSignIn.email(inIDToken: "not a token") == nil)
    }

    @Test func formsAndErrorsReadPlainly() {
        #expect(GoogleSignIn.form(["scope": "openid email", "client_id": "a+b"]) == "client_id=a%2Bb&scope=openid%20email")
        #expect(GoogleSignIn.form(["q": "name = 'Player Sync'"]) == "q=name%20%3D%20%27Player%20Sync%27")
        #expect(GoogleSignIn.errorText(["error": "invalid_grant", "error_description": "Token has been expired or revoked."])
                == "Token has been expired or revoked.")
        #expect(GoogleSignIn.errorText(["error": ["code": 403, "message": "Insufficient Permission"]]) == "Insufficient Permission")
    }

    @Test func noticesWhenDriveWasntAllowed() {
        #expect(GoogleSignIn.grantsDrive("openid https://www.googleapis.com/auth/drive.file https://www.googleapis.com/auth/userinfo.email"))
        #expect(!GoogleSignIn.grantsDrive("openid https://www.googleapis.com/auth/userinfo.email"))
        #expect(GoogleSignIn.grantsDrive(""))
    }
}
