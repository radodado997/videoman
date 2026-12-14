package com.videoman.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HostListTest {

    @Test
    fun parsesCommentsAndDeduplicatesHosts() {
        val hosts = HostList.parse(
            """
                # generated list
                Example.com
                example.com
                media.example.net
            """.trimIndent()
        )

        assertEquals(setOf("example.com", "media.example.net"), hosts)
    }

    @Test
    fun rejectsMalformedAndEmptyLists() {
        val malformed = runCatching { HostList.parse("not a host\n") }
        val publicSuffix = runCatching { HostList.parse("co.uk\n") }
        val empty = runCatching { HostList.parse("# no rules\n") }
        assertTrue(malformed.isFailure)
        assertTrue(publicSuffix.isFailure)
        assertTrue(empty.isFailure)
    }

    @Test
    fun matchesSubdomainsOnLabelBoundariesOnly() {
        val rules = setOf("ads.example.com")

        assertTrue(HostList.matches("ads.example.com", rules))
        assertTrue(HostList.matches("cdn.ads.example.com", rules))
        assertFalse(HostList.matches("notads.example.com", rules))
        assertFalse(HostList.matches("example.com", rules))
    }
}
