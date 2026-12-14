package com.motionsalt.agent

import com.motionsalt.agent.data.GitHubDataRepoClient
import com.motionsalt.core.DataRepoGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class GitHubDataRepoClientTest {
    @Test
    fun refusesPublicCodeRepoAndPublicFlag() {
        assertThrows(IllegalArgumentException::class.java) {
            DataRepoGuard.requirePrivateTarget("motionssalt/motionsalt-agent", true)
        }
        assertThrows(IllegalArgumentException::class.java) {
            DataRepoGuard.requirePrivateTarget("motionssalt/motionsalt-agent-data", false)
        }
        DataRepoGuard.requirePrivateTarget("motionssalt/motionsalt-agent-data", true)
    }

    @Test
    fun accountSlugMatchesBackendDataStoreLayout() {
        assertEquals("victor-main", GitHubDataRepoClient.slug("Victor Main"))
        assertEquals("account", GitHubDataRepoClient.slug("   "))
        assertEquals("acct-1-test", GitHubDataRepoClient.slug("Acct_1@Test!"))
    }
}
