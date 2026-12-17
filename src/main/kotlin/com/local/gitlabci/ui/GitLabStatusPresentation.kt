package com.local.gitlabci.ui

import com.intellij.icons.AllIcons
import com.local.gitlabci.model.Job
import java.time.Duration
import java.time.Instant
import javax.swing.Icon

data class StageGroup(
    val stageName: String,
    val status: String,
    val jobs: List<Job>
)

object GitLabStatusPresentation {

    private val SECTION_MARKER_REGEX = Regex("(?:^|\\n)section_(?:start|end):\\d+:[^\\r\\n]*(?:\\r\\u001B\\[0K|\\r|\\n|$)")
    private val ERASE_LINE_REGEX = Regex("\\u001B\\[0?K")
    private val GH_GROUP_REGEX = Regex("(?m)^(\\d{4}-\\d{2}-\\d{2}T[\\d:.]+Z\\s+)?##\\[group](.*)$")
    private val GH_ENDGROUP_REGEX = Regex("(?m)^(?:\\d{4}-\\d{2}-\\d{2}T[\\d:.]+Z\\s+)?##\\[endgroup]\\s*\\n?")

    fun iconForStatus(status: String?): Icon {
        return when (status?.lowercase()) {
            "success" -> AllIcons.RunConfigurations.TestPassed
            "failed" -> AllIcons.RunConfigurations.TestFailed
            "running" -> AllIcons.Actions.Execute
            "pending", "waiting_for_resource", "preparing", "created", "scheduled" -> AllIcons.RunConfigurations.TestNotRan
            "manual" -> AllIcons.Actions.Pause
            "canceled" -> AllIcons.Actions.Cancel
            "skipped" -> AllIcons.RunConfigurations.TestSkipped
            else -> AllIcons.RunConfigurations.TestUnknown
        }
    }

    fun displayStatus(status: String?): String {
        return when (status?.lowercase()) {
            "success" -> "passed"
            "waiting_for_resource" -> "waiting"
            null, "" -> "unknown"
            else -> status.lowercase()
        }
    }

    fun isActiveStatus(status: String?): Boolean {
        return status?.lowercase() in setOf("running", "pending", "created", "waiting_for_resource", "preparing")
    }

    fun canRetry(status: String?): Boolean {
        return status?.lowercase() in setOf("failed", "canceled", "success")
    }

    fun canCancel(status: String?): Boolean = isActiveStatus(status)

    fun canPlay(status: String?): Boolean = status?.lowercase() == "manual"

    fun groupJobsByStage(jobs: List<Job>): List<StageGroup> {
        if (jobs.isEmpty()) return emptyList()
        val grouped = LinkedHashMap<String, MutableList<Job>>()
        for (job in jobs) {
            grouped.getOrPut(job.stage.ifBlank { "default" }) { mutableListOf() }.add(job)
        }
        return grouped.map { (stage, stageJobs) ->
            StageGroup(
                stageName = stage,
                status = aggregateStageStatus(stageJobs),
                jobs = stageJobs
            )
        }
    }

    fun aggregateStageStatus(jobs: List<Job>): String {
        if (jobs.isEmpty()) return "unknown"
        val statuses = jobs.map { it.status.lowercase() }
        if (statuses.any { it == "running" }) return "running"
        if (statuses.any { it in setOf("pending", "preparing", "waiting_for_resource", "created") }) return "pending"
        if (jobs.any { it.status.equals("failed", ignoreCase = true) && !it.allowFailure }) return "failed"
        if (statuses.any { it == "canceled" }) return "canceled"
        if (statuses.any { it == "manual" }) return "manual"
        if (statuses.all { it == "skipped" }) return "skipped"
        if (statuses.any { it == "success" }) return "success"
        return statuses.first()
    }

    fun formatDuration(seconds: Double?): String {
        if (seconds == null || seconds < 0) return ""
        val total = seconds.toInt()
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return when {
            h > 0 -> "${h}h ${m}m"
            m > 0 -> "${m}m ${s}s"
            else -> "${s}s"
        }
    }

    fun formatRelativeTime(isoTimestamp: String?, now: Instant = Instant.now()): String {
        if (isoTimestamp.isNullOrBlank()) return ""
        val parsed = runCatching { Instant.parse(isoTimestamp) }.getOrNull() ?: return ""
        val seconds = Duration.between(parsed, now).seconds.coerceAtLeast(0)
        return when {
            seconds < 60 -> "just now"
            seconds < 3600 -> "${seconds / 60}m ago"
            seconds < 86_400 -> "${seconds / 3600}h ago"
            else -> "${seconds / 86_400}d ago"
        }
    }

    fun cleanTraceForConsole(rawTrace: String): String {
        if (rawTrace.isEmpty()) return ""
        var cleaned = rawTrace.removePrefix("\uFEFF").replace("\r\n", "\n")
        cleaned = SECTION_MARKER_REGEX.replace(cleaned) { match ->
            if (match.value.startsWith("\n")) "\n" else ""
        }
        cleaned = ERASE_LINE_REGEX.replace(cleaned, "")
        cleaned = GH_GROUP_REGEX.replace(cleaned) { match ->
            val ts = match.groupValues[1]
            val title = match.groupValues[2].trim()
            "$ts▶ $title"
        }
        cleaned = GH_ENDGROUP_REGEX.replace(cleaned, "")
        // Handle carriage returns used by progress spinners inside a line
        cleaned = cleaned.lineSequence().joinToString("\n") { line ->
            val lastCr = line.lastIndexOf('\r')
            if (lastCr >= 0) line.substring(lastCr + 1) else line
        }
        return cleaned
    }
}
