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
        assertFalse(shouldRetryArtwork(DaoYingException("服务请求失败（HTTP 404）")))
        assertFalse(shouldRetryArtwork(DaoYingException("服务返回内容太大")))
        assertFalse(shouldRetryArtwork(IOException("wrapped", DaoYingException("服务返回空内容"))))
    }
}
