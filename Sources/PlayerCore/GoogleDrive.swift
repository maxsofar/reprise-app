import Foundation
import os

private let log = Logger(subsystem: "dev.reprise", category: "GoogleDrive")

/// Something Google said no to, worded for the viewer.
public struct GoogleError: LocalizedError, Sendable, Equatable {
    public let message: String
    public init(_ message: String) { self.message = message }
    public var errorDescription: String? { message }

    public static let signedOut = GoogleError("Google sign-in has ended. Sign in again in Settings.")
    public static let noDrive = GoogleError("Google Drive access wasn't allowed. Sign in again, and allow access to Google Drive files on Google's page.")
}

/// Signing in to Google with a code: the app shows a short code, and the viewer enters it at
/// google.com/device (on this device or another). The same sign-in as the TV's, with the same
/// OAuth client, so every device sees the same Drive folder. Asks only for files the app makes
/// itself (drive.file), plus the account's email address, to show who is signed in.
///
/// `clientID` and `clientSecret` are a "TVs and Limited Input devices" OAuth client from Google
/// Cloud. For an installed app the secret isn't secret; Google still asks for it.
public struct GoogleSignIn: Sendable {
    /// What to show the viewer while they sign in.
    public struct DeviceCode: Sendable, Equatable {
        public let deviceCode: String
        public let userCode: String
        public let url: URL
        public let expiresAt: Date
        public let interval: Int
    }

    /// A finished sign-in: the long-lived refresh token, and the account's email (nil if Google didn't say).
    public struct Account: Sendable, Equatable {
        public let refreshToken: String
        public let email: String?
    }

    public static let driveScope = "https://www.googleapis.com/auth/drive.file"
    public static let scopes = "openid email \(driveScope)"

    let clientID: String
    let clientSecret: String
    let session: URLSession

    public init(clientID: String, clientSecret: String, session: URLSession = .shared) {
        self.clientID = clientID
        self.clientSecret = clientSecret
        self.session = session
    }

    public var configured: Bool { !clientID.isEmpty }

    public func start() async throws -> DeviceCode {
        let (json, code) = try await post("https://oauth2.googleapis.com/device/code",
                                          ["client_id": clientID, "scope": Self.scopes])
        guard let json else { throw GoogleError("Google didn't answer the sign-in request (HTTP \(code)).") }
        guard (200..<300).contains(code), let device = json["device_code"] as? String, let user = json["user_code"] as? String else {
            throw GoogleError("Google refused the sign-in: \(Self.errorText(json))")
        }
        let url = (json["verification_url"] as? String ?? json["verification_uri"] as? String).flatMap(URL.init(string:))
            ?? URL(string: "https://www.google.com/device")!
        return DeviceCode(deviceCode: device, userCode: user, url: url,
                          expiresAt: Date().addingTimeInterval(Self.number(json["expires_in"]) ?? 1800),
                          interval: Int(Self.number(json["interval"]) ?? 5))
    }

    /// Waits until the viewer has signed in. Throws when they decline, the code runs out, or the task is cancelled.
    public func finish(_ code: DeviceCode) async throws -> Account {
        // Waiting in the background, the Mac's App Nap would hold this loop's timer back for minutes.
        let activity = ProcessInfo.processInfo.beginActivity(options: [.userInitiated, .idleSystemSleepDisabled],
                                                             reason: "Waiting for Google sign-in")
        defer { ProcessInfo.processInfo.endActivity(activity) }
        var interval = max(code.interval, 1)
        while Date() < code.expiresAt {
            try await Task.sleep(for: .seconds(interval))
            log.debug("Asking Google whether sign-in has finished")
            guard let (json, _) = try? await post("https://oauth2.googleapis.com/token", [
                "client_id": clientID, "client_secret": clientSecret, "device_code": code.deviceCode,
                "grant_type": "urn:ietf:params:oauth:grant-type:device_code",
            ]), let json else { continue }
            let error = json["error"] as? String
            if let error { log.debug("Google says: \(error, privacy: .public)") }
            switch error {
            case nil:
                // Google's consent page can leave a permission out; without Drive, sync can't work.
                guard Self.grantsDrive(json["scope"] as? String ?? "") else {
                    await revoke(json["refresh_token"] as? String ?? json["access_token"] as? String ?? "")
                    throw GoogleError.noDrive
                }
                guard let refresh = json["refresh_token"] as? String, !refresh.isEmpty else {
                    throw GoogleError("Google gave no lasting sign-in. Try again.")
                }
                return Account(refreshToken: refresh, email: Self.email(inIDToken: json["id_token"] as? String ?? ""))
            case "authorization_pending": continue
            case "slow_down": interval += 5
            case "access_denied": throw GoogleError("Sign-in was declined.")
            case "expired_token": throw GoogleError("The code ran out before sign-in finished. Try again.")
            default: throw GoogleError("Google refused the sign-in: \(Self.errorText(json))")
            }
        }
        throw GoogleError("The code ran out before sign-in finished. Try again.")
    }

    /// A fresh access token for `refreshToken`, and how many seconds it lasts.
    public func accessToken(refreshToken: String) async throws -> (token: String, lasts: TimeInterval) {
        let (json, code) = try await post("https://oauth2.googleapis.com/token", [
            "client_id": clientID, "client_secret": clientSecret,
            "refresh_token": refreshToken, "grant_type": "refresh_token",
        ])
        guard let json else { throw GoogleError("Google didn't answer (HTTP \(code)).") }
        if json["error"] as? String == "invalid_grant" { throw GoogleError.signedOut }
        guard (200..<300).contains(code), let token = json["access_token"] as? String else {
            throw GoogleError("Google refused: \(Self.errorText(json))")
        }
        return (token, Self.number(json["expires_in"]) ?? 3600)
    }

    /// Signs out at Google too, so the sign-in no longer shows in the account's settings.
    public func revoke(_ token: String) async {
        guard !token.isEmpty else { return }
        _ = try? await post("https://oauth2.googleapis.com/revoke", ["token": token])
    }

    private func post(_ url: String, _ fields: [String: String]) async throws -> ([String: Any]?, Int) {
        var req = URLRequest(url: URL(string: url)!, timeoutInterval: 20)
        req.httpMethod = "POST"
        req.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
        req.httpBody = Data(Self.form(fields).utf8)
        let (data, response) = try await session.data(for: req)
        let code = (response as? HTTPURLResponse)?.statusCode ?? 0
        return (try? JSONSerialization.jsonObject(with: data) as? [String: Any], code)
    }

    // MARK: Pieces, apart for tests

    static let unreserved = CharacterSet(charactersIn: "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~")

    static func encode(_ s: String) -> String { s.addingPercentEncoding(withAllowedCharacters: unreserved) ?? s }

    static func form(_ fields: [String: String]) -> String {
        fields.sorted { $0.key < $1.key }.map { encode($0.key) + "=" + encode($0.value) }.joined(separator: "&")
    }

    static func number(_ any: Any?) -> Double? {
        (any as? NSNumber)?.doubleValue ?? (any as? String).flatMap(Double.init)
    }

    static func errorText(_ json: [String: Any]) -> String {
        if let e = json["error"] as? [String: Any], let m = e["message"] as? String { return m }
        if let d = json["error_description"] as? String, !d.isEmpty { return d }
        return json["error"].map { "\($0)" } ?? "unknown error"
    }

    /// Whether a token's granted scopes include Drive. An empty list means Google didn't say: assume yes.
    static func grantsDrive(_ scope: String) -> Bool {
        scope.trimmingCharacters(in: .whitespaces).isEmpty || scope.split(separator: " ").contains { $0 == driveScope }
    }

    /// The email in an ID token's payload. The token came straight from Google over HTTPS, so its signature isn't checked.
    static func email(inIDToken token: String) -> String? {
        let parts = token.split(separator: ".")
        guard parts.count >= 2 else { return nil }
        var b64 = parts[1].replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        while b64.count % 4 != 0 { b64 += "=" }
        guard let data = Data(base64Encoded: b64),
              let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let email = obj["email"] as? String, !email.isEmpty else { return nil }
        return email
    }
}

/// A "Reprise Sync" folder (or an older install's "Player Sync") in the viewer's Google Drive, made by the app: the same small files as
/// in a WebDAV folder, synced the same way. The app sees only what it made (and so does any other
/// app of the same Google Cloud project, like the TV's); the rest of the Drive stays out of reach.
public actor GoogleDriveFolder: SyncFolder {
    public static let folderName = "Reprise Sync"
    /// What installs before the rename called it: still found and used, so their progress stays.
    public static let legacyFolderName = "Player Sync"
    static let folderType = "application/vnd.google-apps.folder"
    static let filesURL = "https://www.googleapis.com/drive/v3/files"
    static let uploadURL = "https://www.googleapis.com/upload/drive/v3/files"

    private let signIn: GoogleSignIn
    private let refreshToken: String
    private var token: String?
    private var expiresAt = Date.distantPast
    private var refreshing: Task<(token: String, lasts: TimeInterval), Error>?
    /// Each file's Drive id, by name, from the last listing.
    private var ids: [String: String] = [:]
    private var folderID: String?

    public init(signIn: GoogleSignIn, refreshToken: String) {
        self.signIn = signIn
        self.refreshToken = refreshToken
    }

    public func list() async throws -> [SyncFolderEntry] {
        let parent = try await folder()
        let (data, code) = try await send(Self.filesURL, query: [
            "q": "'\(parent)' in parents and trashed = false", "pageSize": "1000",
            // Newest first, so when two files share a name (two first writes at once) the newer one is used.
            "orderBy": "modifiedTime desc", "fields": "files(id,name,md5Checksum,modifiedTime,size)",
        ])
        if code == 404 { folderID = nil; ids = [:]; return [] } // the folder was removed meanwhile
        try check(code, data, "read the Drive folder")
        let files = Self.parseList(data)
        ids = Dictionary(files.map { ($0.name, $0.id) }, uniquingKeysWith: { a, _ in a })
        return files.map { SyncFolderEntry(name: $0.name, tag: $0.tag) }
    }

    public func get(_ name: String) async throws -> Data? {
        if ids[name] == nil { _ = try await list() }
        guard let id = ids[name] else { return nil }
        let (data, code) = try await send("\(Self.filesURL)/\(id)", query: ["alt": "media"])
        if code == 404 { ids[name] = nil; return nil }
        try check(code, data, "read \(name)")
        return data
    }

    public func put(_ name: String, _ data: Data) async throws {
        if ids[name] == nil { _ = try await list() }
        if let id = ids[name] {
            let (body, code) = try await send("\(Self.uploadURL)/\(id)", query: ["uploadType": "media"], method: "PATCH",
                                              body: data, type: "application/json; charset=utf-8")
            if code != 404 { return try check(code, body, "save \(name)") }
            ids[name] = nil // removed meanwhile: made anew below
        }
        let (body, type) = Self.multipart(name: name, data: data, parent: try await folder())
        let (answer, code) = try await send(Self.uploadURL, query: ["uploadType": "multipart", "fields": "id"], method: "POST",
                                            body: body, type: type)
        try check(code, answer, "save \(name)")
        if let id = (try? JSONSerialization.jsonObject(with: answer) as? [String: Any])?["id"] as? String { ids[name] = id }
    }

    /// The sync folder's id: the oldest the app made (under either name, so the old one wins), so two devices that made one at once agree; or a new one.
    private func folder() async throws -> String {
        if let folderID { return folderID }
        let (data, code) = try await send(Self.filesURL, query: [
            "q": "(name = '\(Self.folderName)' or name = '\(Self.legacyFolderName)') and mimeType = '\(Self.folderType)' and trashed = false",
            "orderBy": "createdTime", "pageSize": "10", "fields": "files(id,name)",
        ])
        try check(code, data, "find the Drive folder")
        if let found = Self.parseList(data).first {
            folderID = found.id
            return found.id
        }
        let meta = try JSONSerialization.data(withJSONObject: ["name": Self.folderName, "mimeType": Self.folderType])
        let (made, madeCode) = try await send(Self.filesURL, query: ["fields": "id"], method: "POST",
                                              body: meta, type: "application/json; charset=utf-8")
        try check(madeCode, made, "make the Drive folder")
        guard let id = (try? JSONSerialization.jsonObject(with: made) as? [String: Any])?["id"] as? String else {
            throw GoogleError("Google Drive didn't say which folder it made.")
        }
        folderID = id
        return id
    }

    /// The current access token, or a new one when it has run out (or `renew` says Google turned it down).
    /// Requests that ask at once share one refresh.
    private func accessToken(renew: Bool) async throws -> String {
        if !renew, let token, Date() < expiresAt { return token }
        if let refreshing { return try await refreshing.value.token }
        let signIn = signIn, refreshToken = refreshToken
        let task = Task { try await signIn.accessToken(refreshToken: refreshToken) }
        refreshing = task
        defer { refreshing = nil }
        let (fresh, lasts) = try await task.value
        token = fresh
        expiresAt = Date().addingTimeInterval(max(lasts - 60, 30))
        return fresh
    }

    /// Sends with the access token, getting a new one once if Google says it has run out.
    private func send(_ url: String, query: [String: String], method: String = "GET",
                      body: Data? = nil, type: String? = nil) async throws -> (Data, Int) {
        var renew = false
        while true {
            var req = URLRequest(url: URL(string: url + "?" + GoogleSignIn.form(query))!, timeoutInterval: 20)
            req.httpMethod = method
            req.cachePolicy = .reloadIgnoringLocalCacheData
            req.setValue("Bearer " + (try await accessToken(renew: renew)), forHTTPHeaderField: "Authorization")
            if let type { req.setValue(type, forHTTPHeaderField: "Content-Type") }
            req.httpBody = body
            let (data, response) = try await signIn.session.data(for: req)
            let code = (response as? HTTPURLResponse)?.statusCode ?? 0
            if code != 401 || renew { return (data, code) }
            renew = true
        }
    }

    private func check(_ code: Int, _ data: Data, _ doing: String) throws {
        if (200..<300).contains(code) { return }
        let why = (try? JSONSerialization.jsonObject(with: data) as? [String: Any]).map(GoogleSignIn.errorText)
        if code == 401 { throw GoogleError.signedOut }
        if code == 403, why?.localizedCaseInsensitiveContains("insufficient authentication scopes") == true { throw GoogleError.noDrive }
        if code == 403 { throw GoogleError("Google Drive won't let this app \(doing)" + (why.map { ": \($0)" } ?? ".")) }
        throw GoogleError("Couldn't \(doing): Google Drive returned HTTP \(code)" + (why.map { " (\($0))" } ?? "") + ".")
    }

    // MARK: Pieces, apart for tests

    struct DriveFile: Equatable { let id: String; let name: String; let tag: String }

    static func parseList(_ data: Data) -> [DriveFile] {
        guard let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let files = obj["files"] as? [[String: Any]] else { return [] }
        var seen = Set<String>()
        return files.compactMap { f in
            guard let id = f["id"] as? String, let name = f["name"] as? String, !name.isEmpty, seen.insert(name).inserted else { return nil }
            let md5 = f["md5Checksum"] as? String ?? ""
            let tag = md5.isEmpty ? "\(f["modifiedTime"] as? String ?? "")/\(f["size"] as? String ?? "")" : md5
            return DriveFile(id: id, name: name, tag: tag)
        }
    }

    /// A new file's name and place (the sync folder) and its contents, in one upload.
    static func multipart(name: String, data: Data, parent: String) -> (Data, String) {
        let boundary = "player-" + UUID().uuidString
        let meta = (try? JSONSerialization.data(withJSONObject: ["name": name, "parents": [parent]])) ?? Data()
        var body = Data("--\(boundary)\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n".utf8)
        body += meta
        body += Data("\r\n--\(boundary)\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n".utf8)
        body += data
        body += Data("\r\n--\(boundary)--\r\n".utf8)
        return (body, "multipart/related; boundary=\(boundary)")
    }
}

extension FolderSyncTransport {
    /// Sync through the app's sync folder in Google Drive.
    public init(signIn: GoogleSignIn, refreshToken: String, account: String, deviceID: String, deviceName: String) {
        self.init(folder: GoogleDriveFolder(signIn: signIn, refreshToken: refreshToken), id: "gdrive:" + account,
                  deviceID: deviceID, deviceName: deviceName)
    }
}
