package org.dbacenso.field.domain

import org.dbacenso.field.domain.model.ServerUrlValidator
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerUrlValidatorTest {
    @Test
    fun releaseBuildRejectsPlainHttpUrl() {
        val err = ServerUrlValidator.validate("http://censo.altamira.gob.mx", isDebugBuild = false)
        assertNotNull(err)
        assertTrue(err!!.contains("HTTPS"))
    }

    @Test
    fun releaseBuildAcceptsHttpsUrl() {
        val err = ServerUrlValidator.validate("https://censo.altamira.gob.mx/", isDebugBuild = false)
        assertNull(err)
    }

    @Test
    fun debugBuildAllowsLocalhostHttp() {
        val err = ServerUrlValidator.validate("http://127.0.0.1:8000", isDebugBuild = true)
        assertNull(err)
    }

    @Test
    fun rejectsEmptyOrMalformedUrl() {
        assertNotNull(ServerUrlValidator.validate("   ", isDebugBuild = false))
        assertNotNull(ServerUrlValidator.validate("censo.altamira.gob.mx", isDebugBuild = true))
    }
}
