package org.dbacenso.field.domain

import org.dbacenso.field.domain.model.QrTokenPayloadParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class QrTokenPayloadParserTest {

    @Test
    fun parsesRailwayDeepLinkWithTokenAndApiUrl() {
        val raw = "censo://reg?token=a7k9m2&api=https%3A%2F%2Fdbacenso-api-production.up.railway.app"
        val parsed = QrTokenPayloadParser.parse(raw)
        assertNotNull(parsed)
        assertEquals("A7K9M2", parsed!!.token)
        assertEquals("https://dbacenso-api-production.up.railway.app", parsed.apiUrl)
    }

    @Test
    fun parsesVercelCampoHttpsLinkAndBareSixCharToken() {
        val webQr = QrTokenPayloadParser.parse("https://dbacenso.vercel.app/campo?token=q9x4m2")
        assertNotNull(webQr)
        assertEquals("Q9X4M2", webQr!!.token)
        assertNull(webQr.apiUrl)

        val bare = QrTokenPayloadParser.parse(" k3m8p2 ")
        assertNotNull(bare)
        assertEquals("K3M8P2", bare!!.token)
        assertNull(bare.apiUrl)
    }

    @Test
    fun rejectsMalformedOrNonTokenQrStrings() {
        assertNull(QrTokenPayloadParser.parse("https://example.com/hello"))
        assertNull(QrTokenPayloadParser.parse("ABC"))
        assertNull(QrTokenPayloadParser.parse(""))
    }
}
