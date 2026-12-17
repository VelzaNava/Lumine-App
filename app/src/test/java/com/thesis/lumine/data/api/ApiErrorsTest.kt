package com.thesis.lumine.data.api

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

class ApiErrorsTest {

    @Test
    fun failuresBeforeAnyConnectionNeverReachedTheServer() {
        assertTrue(UnknownHostException("lumine.example").neverReachedServer())
        assertTrue(
            ConnectException("Failed to connect to lumine.example/203.0.113.5:443").neverReachedServer()
        )
        assertTrue(SSLHandshakeException("Handshake failed").neverReachedServer())
        assertTrue(
            SocketTimeoutException("failed to connect to lumine.example/203.0.113.5 (port 443) after 15000ms")
                .neverReachedServer()
        )
    }

    @Test
    fun failuresAfterSendingMayHaveReachedTheServer() {
        assertFalse(SocketTimeoutException("timeout").neverReachedServer())
        assertFalse(SocketTimeoutException("Read timed out").neverReachedServer())
        assertFalse(
            IOException("unexpected end of stream on https://lumine.example/...").neverReachedServer()
        )
    }
}
