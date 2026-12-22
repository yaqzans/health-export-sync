package com.healthexport.sync

import com.healthexport.sync.data.maskWebAppUrl
import com.healthexport.sync.data.parseSetupCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupCodeTest {

    private val url = "https://script.google.com/macros/s/AKfycbxEXAMPLEdeploymentId123/exec"
    private val token = "0123456789abcdef0123456789abcdef"

    @Test
    fun goodCodeIsSplitIntoUrlAndToken() {
        val parsed = parseSetupCode("$url#k=$token")
        assertNull(parsed.error)
        assertEquals(url, parsed.url)
        assertEquals(token, parsed.token)
    }

    @Test
    fun whitespaceAndLineBreaksFromCopyingAreIgnored() {
        val parsed = parseSetupCode("  \n$url\n#k= $token \t\n")
        assertNull(parsed.error)
        assertEquals(url, parsed.url)
        assertEquals(token, parsed.token)
    }

    @Test
    fun splitsOnlyAtFirstMarker() {
        val parsed = parseSetupCode("$url#k=abc#k=def")
        assertNull(parsed.error)
        assertEquals("abc#k=def", parsed.token)
    }

    @Test
    fun devUrlIsRejectedWithClearMessage() {
        val parsed = parseSetupCode("https://script.google.com/macros/s/AKfycbxEXAMPLE/dev#k=$token")
        assertNotNull(parsed.error)
        assertTrue(parsed.error!!.contains("/dev"))
    }

    @Test
    fun missingMarkerIsRejected() {
        val urlOnly = parseSetupCode(url)
        assertNotNull(urlOnly.error)
        assertTrue(urlOnly.error!!.contains("#k="))

        val junk = parseSetupCode("hello there")
        assertNotNull(junk.error)
        assertTrue(junk.error!!.contains("Connect your phone"))
    }

    @Test
    fun wrongHostEmptyTokenAndBlankAreRejected() {
        assertNotNull(parseSetupCode("https://example.com/macros/s/x/exec#k=$token").error)
        assertNotNull(parseSetupCode("http://script.google.com/macros/s/x/exec#k=$token").error)
        assertNotNull(parseSetupCode("https://script.google.com/macros/s/x/edit#k=$token").error)
        assertNotNull(parseSetupCode("$url#k=").error)
        assertNotNull(parseSetupCode("   ").error)
    }

    @Test
    fun maskHidesMostOfTheDeploymentId() {
        val masked = maskWebAppUrl(url)
        assertFalse(masked.contains("EXAMPLEdeployment"))
        assertTrue(masked.startsWith("https://script.google.com/macros/s/AKfycb..."))
        assertTrue(masked.endsWith("/exec"))
    }
}
