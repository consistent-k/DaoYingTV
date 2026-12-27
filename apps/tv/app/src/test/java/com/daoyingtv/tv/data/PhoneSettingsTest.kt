package com.daoyingtv.tv.data

import java.net.Inet4Address
import java.net.InetAddress
import java.net.ServerSocket
import org.junit.Assert.*
import org.junit.Test

class PhoneSettingsTest {
    @Test fun onePairingDoesNotExposeTheSessionToAnotherPhone() {
        val pairing = PhoneSettingsPairing()
        assertFalse(pairing.authorized(null))
        assertFalse(pairing.authorized("Bearer " + pairing.qrKey))
        assertNull(pairing.pair("bad-code"))
        val token = requireNotNull(pairing.pair(pairing.code))
        assertTrue(pairing.authorized("Bearer " + token))
        assertNull(pairing.pair(pairing.qrKey))
        assertNull(pairing.pair(pairing.code))
    }

    @Test fun guessingIsBoundedAndTheHighEntropyQrStillWorks() {
        val pairing = PhoneSettingsPairing()
        repeat(8) { assertNull(pairing.pair("00000000")) }
        assertNull(pairing.pair(pairing.code))
        assertNotNull(pairing.pair(pairing.qrKey))
    }

    @Test fun passwordCanOnlyBeSentToTheServiceThatRequestedIt() {
        val challenged = "http://tv.example:8080/prefix"
        assertTrue(canSubmitPhonePassword("$challenged/", "$challenged/", true, false))
        assertFalse(canSubmitPhonePassword("http://other.example:8080/prefix", challenged, true, false))
        assertFalse(canSubmitPhonePassword("https://tv.example:8080/prefix", challenged, true, false))
        assertFalse(canSubmitPhonePassword(challenged, challenged, false, false))
        assertFalse(canSubmitPhonePassword(challenged, challenged, true, true))
    }

    @Test fun reopenedSettingsReuseTheAddressButRotateTheQrProof() {
        val local = InetAddress.getByName("127.0.0.1") as Inet4Address
        val port = ServerSocket(0, 1, local).use { it.localPort }
        var firstQr = ""
        val first = PhoneSettingsServer(local, 24, emptyMap(), port) { _, _ -> error("No request is expected") }
        first.use {
            firstQr = it.qrAddress
            assertTrue(it.isOpen)
        }
        assertFalse(first.isOpen)
        PhoneSettingsServer(local, 24, emptyMap(), port) { _, _ -> error("No request is expected") }.use {
            assertEquals(first.address, it.address)
            assertNotEquals(firstQr, it.qrAddress)
            assertTrue(it.isOpen)
        }
    }

    @Test fun searchAndSettingsHaveSeparateAuthorizedRoutes() {
        for (searchOnly in listOf(false, true)) {
            assertEquals(PhoneSessionEndpoint.Pair, phoneSessionEndpoint("POST", "/api/pair", searchOnly))
            assertEquals(PhoneSessionEndpoint.Session, phoneSessionEndpoint("GET", "/api/session", searchOnly))
            assertNull(phoneSessionEndpoint("GET", "/api/search", searchOnly))
            assertNull(phoneSessionEndpoint("POST", "/api/settings", searchOnly))
        }
        assertEquals(PhoneSessionEndpoint.Settings, phoneSessionEndpoint("GET", "/api/settings", false))
        assertEquals(PhoneSessionEndpoint.Action, phoneSessionEndpoint("POST", "/api/action", false))
        assertNull(phoneSessionEndpoint("POST", "/api/search", false))
        assertEquals(PhoneSessionEndpoint.Search, phoneSessionEndpoint("POST", "/api/search", true))
        assertNull(phoneSessionEndpoint("GET", "/api/settings", true))
        assertNull(phoneSessionEndpoint("POST", "/api/action", true))
    }

    @Test fun phoneSearchAcceptsOnlyBoundedNonblankKeywords() {
        assertEquals("电影 2026", phoneSearchQuery("  电影 2026  "))
        assertEquals("a".repeat(MAX_PHONE_SEARCH_LENGTH), phoneSearchQuery("a".repeat(MAX_PHONE_SEARCH_LENGTH)))
        assertNull(phoneSearchQuery("a".repeat(MAX_PHONE_SEARCH_LENGTH + 1)))
        assertNull(phoneSearchQuery("  "))
        assertNull(phoneSearchQuery("abc\nxyz"))
        assertNull(phoneSearchQuery("abc\u0000"))
        assertNull(phoneSearchQuery(null))
    }

    @Test fun onlyPrivatePeersOnTheBoundSubnetAreAllowed() {
        val local = InetAddress.getByName("192.168.50.20") as Inet4Address
        assertTrue(inPhoneSettingsSubnet(local, InetAddress.getByName("192.168.50.25"), 24))
        assertFalse(inPhoneSettingsSubnet(local, InetAddress.getByName("192.168.51.25"), 24))
        assertFalse(inPhoneSettingsSubnet(local, InetAddress.getByName("127.0.0.1"), 24))
    }
}
