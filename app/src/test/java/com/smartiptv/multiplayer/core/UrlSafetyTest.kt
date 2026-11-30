package com.smartiptv.multiplayer.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class UrlSafetyTest {
    @Test fun validation() {
        assertNull(UrlSafety.problem("https://a.example.com/x"))
        assertNull(UrlSafety.problem("http://a.example.com:8080/x"))
        assertNull(UrlSafety.problem("xtream://3/live/1.ts"))
        assertEquals("unsupported_scheme", UrlSafety.problem("file:///sdcard/x"))
        assertEquals("unsupported_scheme", UrlSafety.problem("javascript:alert(1)"))
        assertEquals("invalid_characters", UrlSafety.problem("https://a b/"))
        assertEquals("empty", UrlSafety.problem(" "))
        assertFalse(UrlSafety.isHttps("http://x"))
    }

    @Test fun `redaction removes credentials, tokens and IPs`() {
        assertEquals("http://s:80/live/<user>/<pass>/1.ts", UrlSafety.redact("http://s:80/live/bob/secret/1.ts"))
        assertEquals("https://a/x?username=<redacted>&password=<redacted>&token=<redacted>",
            UrlSafety.redact("https://a/x?username=bob&password=pw&token=abc"))
        assertEquals("from <ip>", UrlSafety.redact("from 203.0.113.9"))
        assertEquals("Authorization: Bearer <redacted>", UrlSafety.redact("Authorization: Bearer abc.def"))
    }
}
