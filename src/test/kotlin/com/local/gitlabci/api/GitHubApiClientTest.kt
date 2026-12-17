package com.local.gitlabci.api

import org.junit.Assert.*
import org.junit.Test

class GitHubApiClientTest {

    @Test
    fun `computes api base url for github com and github enterprise`() {
        assertEquals("https://api.github.com", GitHubApiClient.apiBaseUrl("https://github.com"))
        assertEquals("https://api.github.com", GitHubApiClient.apiBaseUrl("https://github.com/"))
        assertEquals("https://api.github.com", GitHubApiClient.apiBaseUrl("https://api.github.com"))
        assertEquals("https://github.company.com/api/v3", GitHubApiClient.apiBaseUrl("https://github.company.com"))
        assertEquals("https://github.company.com/api/v3", GitHubApiClient.apiBaseUrl("https://github.company.com/api/v3"))
    }

    @Test
    fun `maps github workflow and job status and conclusion to unified status`() {
        assertEquals("running", GitHubApiClient.mapStatus("in_progress", null))
        assertEquals("pending", GitHubApiClient.mapStatus("queued", null))
        assertEquals("pending", GitHubApiClient.mapStatus("waiting", null))
        assertEquals("success", GitHubApiClient.mapStatus("completed", "success"))
        assertEquals("failed", GitHubApiClient.mapStatus("completed", "failure"))
        assertEquals("failed", GitHubApiClient.mapStatus("completed", "timed_out"))
        assertEquals("canceled", GitHubApiClient.mapStatus("completed", "cancelled"))
        assertEquals("skipped", GitHubApiClient.mapStatus("completed", "skipped"))
        assertEquals("manual", GitHubApiClient.mapStatus("completed", "action_required"))
    }

    @Test
    fun `computes duration between iso timestamps`() {
        val sec = GitHubApiClient.computeDurationSeconds(
            "2026-12-17T10:00:00Z",
            "2026-12-17T10:01:35Z"
        )
        assertEquals(95.0, sec!!, 0.001)
        assertNull(GitHubApiClient.computeDurationSeconds("2026-12-17T10:00:00Z", null))
    }
}
