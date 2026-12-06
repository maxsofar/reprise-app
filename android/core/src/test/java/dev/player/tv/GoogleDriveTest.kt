package dev.player.tv

import dev.player.tv.data.GoogleDriveFolder
import dev.player.tv.data.GoogleSignIn
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GoogleDriveTest {
    @Test fun listingKeepsTheNewestOfEachName() {
        val files = GoogleDriveFolder.parseList(
            """{"files":[
                {"id":"b","name":"progress-TV.json","md5Checksum":"m2","modifiedTime":"2026-12-06T10:00:00Z"},
                {"id":"a","name":"progress-TV.json","md5Checksum":"m1","modifiedTime":"2026-12-05T10:00:00Z"},
                {"id":"c","name":"progress-MAC.json","modifiedTime":"2026-12-04T10:00:00Z","size":"42"}
            ]}"""
        )
        assertEquals(listOf("b" to "m2", "c" to "2026-12-04T10:00:00Z/42"), files.map { it.id to it.tag })
        assertEquals(emptyList<Any>(), GoogleDriveFolder.parseList("{}"))
    }

    @Test fun newFilesGoInTheSyncFolder() {
        val (body, type) = GoogleDriveFolder.multipart("progress-TV.json", """{"records":[]}""", "folder1")
        val boundary = type.substringAfter("boundary=")
        val parts = String(body).split("--$boundary")
        assertTrue(type.startsWith("multipart/related"))
        val meta = JSONObject(parts[1].substringAfter("\r\n\r\n").trim())
        assertEquals("progress-TV.json", meta.getString("name"))
        assertEquals("folder1", meta.getJSONArray("parents").getString(0))
        assertEquals("""{"records":[]}""", parts[2].substringAfter("\r\n\r\n").trim())
        assertEquals("--\r\n", parts[3])
    }

    @Test fun readsTheAccountsEmail() {
        val payload = java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString("""{"iss":"https://accounts.google.com","email":"me@example.com"}""".toByteArray())
        assertEquals("me@example.com", GoogleSignIn.emailIn("e30.$payload.sig"))
        assertNull(GoogleSignIn.emailIn("not a token"))
    }

    @Test fun formsAndErrorsReadPlainly() {
        assertEquals("client_id=a+b&scope=openid+email", GoogleSignIn.form("client_id" to "a b", "scope" to "openid email"))
        assertEquals("Token has been expired or revoked.",
            GoogleSignIn.errorOf(JSONObject("""{"error":"invalid_grant","error_description":"Token has been expired or revoked."}""")))
        assertEquals("Insufficient Permission",
            GoogleSignIn.errorOf(JSONObject("""{"error":{"code":403,"message":"Insufficient Permission"}}""")))
    }

    @Test fun noticesWhenDriveWasntAllowed() {
        assertTrue(GoogleSignIn.grantsDrive("openid https://www.googleapis.com/auth/drive.file https://www.googleapis.com/auth/userinfo.email"))
        assertEquals(false, GoogleSignIn.grantsDrive("openid https://www.googleapis.com/auth/userinfo.email"))
        assertTrue(GoogleSignIn.grantsDrive(""))
    }
}
