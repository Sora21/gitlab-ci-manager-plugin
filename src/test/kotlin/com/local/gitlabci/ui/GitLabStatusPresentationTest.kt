package com.local.gitlabci.ui

import com.local.gitlabci.model.Job
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class GitLabStatusPresentationTest {

    @Test
    fun `groups jobs by stage in appearance order and aggregates stage status`() {
        val jobs = listOf(
            Job(id = 1, name = "compile", stage = "build", status = "success"),
            Job(id = 2, name = "lint", stage = "test", status = "failed", allowFailure = true),
            Job(id = 3, name = "unit", stage = "test", status = "success"),
            Job(id = 4, name = "e2e", stage = "test", status = "failed", allowFailure = false),
            Job(id = 5, name = "deploy-prod", stage = "deploy", status = "manual")
        )

        val stages = GitLabStatusPresentation.groupJobsByStage(jobs)
        assertEquals(listOf("build", "test", "deploy"), stages.map { it.stageName })
        assertEquals("success", stages[0].status)
        assertEquals("failed", stages[1].status)
        assertEquals("manual", stages[2].status)
        assertEquals(3, stages[1].jobs.size)
    }

    @Test
    fun `ignores allowFailure failed job when computing stage status`() {
        val jobs = listOf(
            Job(id = 1, name = "lint", stage = "test", status = "failed", allowFailure = true),
            Job(id = 2, name = "unit", stage = "test", status = "success")
        )
        assertEquals("success", GitLabStatusPresentation.aggregateStageStatus(jobs))
    }

    @Test
    fun `cleans gitlab section markers while preserving ansi color codes`() {
        val raw = "section_start:1700000000:script\r\u001B[0K\u001B[32;1mRunning tests\u001B[0;m\n" +
            "OK\n" +
            "section_end:1700000005:script\r\u001B[0K"
        val cleaned = GitLabStatusPresentation.cleanTraceForConsole(raw)
        assertEquals("\u001B[32;1mRunning tests\u001B[0;m\nOK\n", cleaned)
    }

    @Test
    fun `cleans github actions group markers while preserving timestamps`() {
        val raw = "2026-12-17T10:00:00Z ##[group]Run gradle test\n" +
            "2026-12-17T10:00:01Z BUILD SUCCESSFUL\n" +
            "2026-12-17T10:00:01Z ##[endgroup]\n"
        val cleaned = GitLabStatusPresentation.cleanTraceForConsole(raw)
        assertEquals("2026-12-17T10:00:00Z ▶ Run gradle test\n2026-12-17T10:00:01Z BUILD SUCCESSFUL\n", cleaned)
    }

    @Test
    fun `formats duration and relative timestamps`() {
        assertEquals("45s", GitLabStatusPresentation.formatDuration(45.2))
        assertEquals("2m 5s", GitLabStatusPresentation.formatDuration(125.0))
        assertEquals("1h 1m", GitLabStatusPresentation.formatDuration(3665.0))

        val now = Instant.parse("2026-12-17T12:00:00Z")
        assertEquals("just now", GitLabStatusPresentation.formatRelativeTime("2026-12-17T11:59:30Z", now))
        assertEquals("15m ago", GitLabStatusPresentation.formatRelativeTime("2026-12-17T11:45:00Z", now))
        assertEquals("3h ago", GitLabStatusPresentation.formatRelativeTime("2026-12-17T09:00:00Z", now))
    }
}
