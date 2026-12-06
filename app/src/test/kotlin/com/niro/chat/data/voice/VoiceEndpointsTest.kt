package com.niro.chat.data.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The optional cloud paths may only ever point at a plain https base, or they are off. */
class VoiceEndpointsTest {

    @Test
    fun `https bases are accepted and trailing slashes removed`() {
        assertEquals("https://api.example.com/v1", VoiceEndpoints.normalizeBase("https://api.example.com/v1/"))
        assertEquals("https://api.example.com/v1", VoiceEndpoints.normalizeBase("  https://api.example.com/v1  "))
        assertEquals("https://api.example.com", VoiceEndpoints.normalizeBase("https://api.example.com"))
    }

    @Test
    fun `plain http is refused because a credential would travel in clear text`() {
        assertNull(VoiceEndpoints.normalizeBase("http://api.example.com/v1"))
        assertNull(VoiceEndpoints.normalizeBase("ftp://api.example.com"))
        assertNull(VoiceEndpoints.normalizeBase("api.example.com/v1"))
    }

    @Test
    fun `a url with credentials, query or fragment is refused`() {
        assertNull(VoiceEndpoints.normalizeBase("https://user:token@api.example.com/v1"))
        assertNull(VoiceEndpoints.normalizeBase("https://api.example.com/v1?key=abc"))
        assertNull(VoiceEndpoints.normalizeBase("https://api.example.com/v1#frag"))
        assertNull(VoiceEndpoints.normalizeBase("https://"))
        assertNull(VoiceEndpoints.normalizeBase(""))
        assertNull(VoiceEndpoints.normalizeBase("   "))
    }

    @Test
    fun `paths join onto a valid base only`() {
        assertEquals(
            "https://api.example.com/v1/audio/transcriptions",
            VoiceEndpoints.join("https://api.example.com/v1/", "/audio/transcriptions"),
        )
        assertNull(VoiceEndpoints.join("http://api.example.com/v1", "audio/speech"))
    }

    @Test
    fun `a path is enabled only when every part is present`() {
        val complete = CloudVoiceSettings(
            enabled = true,
            endpoint = "https://api.example.com/v1",
            model = "whisper-1",
            credentialPresent = true,
            credentialReadable = true,
        )
        assertEquals(true, complete.configured)
        assertEquals(false, complete.misconfigured)

        assertEquals(false, complete.copy(enabled = false).configured)
        assertEquals(false, complete.copy(endpoint = "http://api.example.com").configured)
        assertEquals(false, complete.copy(model = "").configured)
        assertEquals(false, complete.copy(credentialReadable = false).configured)
        assertEquals(true, complete.copy(credentialReadable = false).misconfigured)
    }
}
