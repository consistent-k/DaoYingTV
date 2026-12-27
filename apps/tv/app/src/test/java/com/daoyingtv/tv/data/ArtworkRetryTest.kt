package com.daoyingtv.tv.data

import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import org.junit.Assert.*
import org.junit.Test

class ArtworkRetryTest {
    @Test
    fun retriesTransportErrorsButNeverTlsOrDnsFailures() {
        assertTrue(shouldRetryArtwork(SocketTimeoutException()))
        assertTrue(shouldRetryArtwork(IOException("stream reset")))
        assertFalse(shouldRetryArtwork(SSLHandshakeException("invalid certificate")))
        assertFalse(shouldRetryArtwork(SSLPeerUnverifiedException("hostname mismatch")))
        assertFalse(shouldRetryArtwork(UnknownHostException()))
    }
}
