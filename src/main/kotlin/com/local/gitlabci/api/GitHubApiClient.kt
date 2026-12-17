package com.local.gitlabci.api

import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import com.local.gitlabci.auth.GitLabAccount
import com.local.gitlabci.model.CiVariable
import com.local.gitlabci.model.CiWorkflow
import com.local.gitlabci.model.GitLabUser
import com.local.gitlabci.model.Job
import com.local.gitlabci.model.Pipeline
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.time.Instant

class GitHubApiClient {

    private val gson = Gson()

    private data class GitHubUserResponse(
        val id: Long? = null,
        val login: String? = null,
        val name: String? = null,
        val email: String? = null,
        @SerializedName("html_url") val htmlUrl: String? = null
    )

    private data class GitHubActor(
        val id: Long? = null,
        val login: String? = null
    )

    private data class GitHubWorkflowRun(
        val id: Long,
        val name: String? = null,
        @SerializedName("display_title") val displayTitle: String? = null,
        @SerializedName("run_number") val runNumber: Long? = null,
        val status: String? = null,
        val conclusion: String? = null,
        @SerializedName("head_branch") val headBranch: String? = null,
        @SerializedName("head_sha") val headSha: String? = null,
        @SerializedName("html_url") val htmlUrl: String? = null,
        @SerializedName("created_at") val createdAt: String? = null,
        @SerializedName("updated_at") val updatedAt: String? = null,
        @SerializedName("run_started_at") val runStartedAt: String? = null,
        val actor: GitHubActor? = null,
        val event: String? = null
    )

    private data class GitHubRunsResponse(
        @SerializedName("workflow_runs") val workflowRuns: List<GitHubWorkflowRun> = emptyList()
    )

    private data class GitHubJobResponse(
        val id: Long,
        @SerializedName("run_id") val runId: Long? = null,
        val name: String,
        @SerializedName("workflow_name") val workflowName: String? = null,
        val status: String? = null,
        val conclusion: String? = null,
        @SerializedName("started_at") val startedAt: String? = null,
        @SerializedName("completed_at") val completedAt: String? = null,
        @SerializedName("html_url") val htmlUrl: String? = null
    )

    private data class GitHubJobsResponse(
        val jobs: List<GitHubJobResponse> = emptyList()
    )

    private data class GitHubWorkflowItem(
        val id: Long,
        val name: String,
        val path: String,
        val state: String? = null
    )

    private data class GitHubWorkflowsResponse(
        val workflows: List<GitHubWorkflowItem> = emptyList()
    )

    private data class GitHubDispatchRequest(
        val ref: String,
        val inputs: Map<String, String> = emptyMap()
    )

    private fun newRequest(config: GitLabConnectionConfig, url: String): HttpRequest.Builder {
        val token = config.token.trim()
        if (token.isBlank()) throw IllegalStateException("GitHub Personal Access Token is missing for ${config.baseUrl}.")
        return HttpRequest.newBuilder()
            .uri(URI.create(url))
            .timeout(Duration.ofSeconds(30))
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", "GitLab-CI-Manager-IntelliJ")
    }

    private fun send(config: GitLabConnectionConfig, request: HttpRequest): HttpResponse<String> {
        val response = CiHttpClientFactory.getClient(config).send(request, HttpResponse.BodyHandlers.ofString())
        if (response.statusCode() !in 200..299) {
            throw IOException("GitHub API HTTP ${response.statusCode()}: ${response.body()}")
        }
        return response
    }

    private fun repoPath(config: GitLabConnectionConfig, projectPath: String): Pair<String, String> {
        val apiBase = apiBaseUrl(config.baseUrl)
        val clean = projectPath.trim().trim('/')
        val parts = clean.split('/').filter { it.isNotBlank() }
        if (parts.size != 2) {
            throw IllegalStateException("GitHub repository must be in 'owner/repo' format (got '$projectPath').")
        }
        val owner = URLEncoder.encode(parts[0], StandardCharsets.UTF_8)
        val repo = URLEncoder.encode(parts[1], StandardCharsets.UTF_8)
        return apiBase to "$owner/$repo"
    }

    fun verifyUser(config: GitLabConnectionConfig): GitLabUser {
        val apiBase = apiBaseUrl(config.baseUrl)
        val req = newRequest(config, "$apiBase/user").GET().build()
        val ghUser = gson.fromJson(send(config, req).body(), GitHubUserResponse::class.java)
        return GitLabUser(
            id = ghUser.id,
            name = ghUser.name ?: ghUser.login,
            username = ghUser.login,
            email = ghUser.email,
            webUrl = ghUser.htmlUrl
        )
    }

    fun listWorkflowRuns(
        config: GitLabConnectionConfig,
        projectPath: String,
        limit: Int = 25,
        branch: String? = null
    ): List<Pipeline> {
        val (apiBase, repo) = repoPath(config, projectPath)
        val safeLimit = limit.coerceIn(1, 100)
        val branchQuery = branch?.takeIf { it.isNotBlank() }?.let {
            "&branch=${URLEncoder.encode(it, StandardCharsets.UTF_8)}"
        } ?: ""
        val req = newRequest(config, "$apiBase/repos/$repo/actions/runs?per_page=$safeLimit$branchQuery")
            .GET()
            .build()
        val parsed = gson.fromJson(send(config, req).body(), GitHubRunsResponse::class.java)
        return parsed?.workflowRuns?.map { it.toPipeline() } ?: emptyList()
    }

    fun listRunJobs(config: GitLabConnectionConfig, projectPath: String, runId: Long): List<Job> {
        val (apiBase, repo) = repoPath(config, projectPath)
        val req = newRequest(config, "$apiBase/repos/$repo/actions/runs/$runId/jobs?per_page=100")
            .GET()
            .build()
        val parsed = gson.fromJson(send(config, req).body(), GitHubJobsResponse::class.java)
        return parsed?.jobs?.map { it.toJob(runId) } ?: emptyList()
    }

    fun getJob(config: GitLabConnectionConfig, projectPath: String, jobId: Long): Job {
        val (apiBase, repo) = repoPath(config, projectPath)
        val req = newRequest(config, "$apiBase/repos/$repo/actions/jobs/$jobId").GET().build()
        val ghJob = gson.fromJson(send(config, req).body(), GitHubJobResponse::class.java)
        return ghJob.toJob(ghJob.runId)
    }

    fun getJobLogs(config: GitLabConnectionConfig, projectPath: String, jobId: Long): String {
        val (apiBase, repo) = repoPath(config, projectPath)
        val req = newRequest(config, "$apiBase/repos/$repo/actions/jobs/$jobId/logs").GET().build()
        val noRedirectClient = CiHttpClientFactory.getClient(config, followRedirects = false)
        val initial = noRedirectClient.send(req, HttpResponse.BodyHandlers.ofString())

        if (initial.statusCode() in 200..299) {
            return initial.body()
        }

        if (initial.statusCode() in setOf(301, 302, 303, 307, 308)) {
            val location = initial.headers().firstValue("Location").orElse(null)
                ?: throw IOException("GitHub API returned ${initial.statusCode()} without Location header.")
            // Signed blob URLs reject requests carrying the GitHub Authorization header.
            val blobReq = HttpRequest.newBuilder()
                .uri(URI.create(location))
                .timeout(Duration.ofSeconds(30))
                .GET()
                .build()
            val blobResp = CiHttpClientFactory.getClient(config, followRedirects = true)
                .send(blobReq, HttpResponse.BodyHandlers.ofString())
            if (blobResp.statusCode() !in 200..299) {
                throw IOException("Failed to fetch GitHub job logs (HTTP ${blobResp.statusCode()}).")
            }
            return blobResp.body()
        }

        throw IOException("GitHub API HTTP ${initial.statusCode()}: ${initial.body()}")
    }

    fun rerunWorkflow(config: GitLabConnectionConfig, projectPath: String, runId: Long) {
        val (apiBase, repo) = repoPath(config, projectPath)
        val req = newRequest(config, "$apiBase/repos/$repo/actions/runs/$runId/rerun")
            .POST(HttpRequest.BodyPublishers.noBody())
            .build()
        send(config, req)
    }

    fun cancelWorkflow(config: GitLabConnectionConfig, projectPath: String, runId: Long) {
        val (apiBase, repo) = repoPath(config, projectPath)
        val req = newRequest(config, "$apiBase/repos/$repo/actions/runs/$runId/cancel")
            .POST(HttpRequest.BodyPublishers.noBody())
            .build()
        send(config, req)
    }

    fun rerunJob(config: GitLabConnectionConfig, projectPath: String, jobId: Long) {
        val (apiBase, repo) = repoPath(config, projectPath)
        val req = newRequest(config, "$apiBase/repos/$repo/actions/jobs/$jobId/rerun")
            .POST(HttpRequest.BodyPublishers.noBody())
            .build()
        send(config, req)
    }

    fun listWorkflows(config: GitLabConnectionConfig, projectPath: String): List<CiWorkflow> {
        val (apiBase, repo) = repoPath(config, projectPath)
        val req = newRequest(config, "$apiBase/repos/$repo/actions/workflows?per_page=100")
            .GET()
            .build()
        val parsed = gson.fromJson(send(config, req).body(), GitHubWorkflowsResponse::class.java)
        return parsed?.workflows
            ?.filter { it.state == null || it.state.equals("active", ignoreCase = true) }
            ?.map { CiWorkflow(id = it.id, name = it.name, path = it.path) }
            ?: emptyList()
    }

    fun dispatchWorkflow(
        config: GitLabConnectionConfig,
        projectPath: String,
        workflowIdOrFile: String,
        ref: String,
        variables: List<CiVariable>
    ) {
        val (apiBase, repo) = repoPath(config, projectPath)
        val encodedWorkflow = URLEncoder.encode(workflowIdOrFile.trim(), StandardCharsets.UTF_8)
        val inputs = variables.associate { it.key to it.value }
        val payload = gson.toJson(GitHubDispatchRequest(ref = ref.trim(), inputs = inputs))
        val req = newRequest(config, "$apiBase/repos/$repo/actions/workflows/$encodedWorkflow/dispatches")
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(payload))
            .build()
        send(config, req)
    }

    private fun GitHubWorkflowRun.toPipeline(): Pipeline {
        val unifiedStatus = mapStatus(status, conclusion)
        val endTime = if (status.equals("completed", ignoreCase = true)) updatedAt else null
        val durationSec = computeDurationSeconds(runStartedAt ?: createdAt, endTime)
        val label = name?.takeIf { it.isNotBlank() } ?: displayTitle ?: "Workflow"
        val numberSuffix = runNumber?.let { " #$it" } ?: " #$id"
        return Pipeline(
            id = id,
            iid = runNumber,
            status = unifiedStatus,
            ref = headBranch ?: "",
            sha = headSha ?: "",
            source = event,
            webUrl = htmlUrl,
            createdAt = createdAt,
            updatedAt = updatedAt,
            duration = durationSec,
            user = actor?.login?.let { GitLabUser(id = actor.id, username = it) },
            title = "$label$numberSuffix"
        )
    }

    private fun GitHubJobResponse.toJob(fallbackRunId: Long?): Job {
        val unifiedStatus = mapStatus(status, conclusion)
        val durationSec = computeDurationSeconds(startedAt, completedAt)
        return Job(
            id = id,
            name = name,
            stage = workflowName?.takeIf { it.isNotBlank() } ?: "jobs",
            status = unifiedStatus,
            duration = durationSec,
            webUrl = htmlUrl,
            allowFailure = false,
            runId = runId ?: fallbackRunId
        )
    }

    companion object {
        fun apiBaseUrl(instanceUrl: String): String {
            val normalized = GitLabAccount.normalizeInstanceUrl(instanceUrl)
            if (normalized.isBlank()) throw IllegalStateException("GitHub Instance URL is not configured.")
            val uri = runCatching { URI(normalized) }.getOrNull()
            val host = uri?.host?.lowercase()
            return if (host == "github.com" || host == "api.github.com") {
                "https://api.github.com"
            } else {
                val base = normalized.trimEnd('/')
                if (base.endsWith("/api/v3")) base else "$base/api/v3"
            }
        }

        internal fun mapStatus(status: String?, conclusion: String?): String {
            if (status.equals("completed", ignoreCase = true)) {
                return when (conclusion?.lowercase()) {
                    "success", "neutral" -> "success"
                    "failure", "timed_out", "startup_failure" -> "failed"
                    "cancelled", "canceled" -> "canceled"
                    "skipped" -> "skipped"
                    "action_required" -> "manual"
                    null, "" -> "unknown"
                    else -> conclusion.lowercase()
                }
            }
            return when (status?.lowercase()) {
                "in_progress" -> "running"
                "queued", "waiting", "requested", "pending" -> "pending"
                null, "" -> "unknown"
                else -> status.lowercase()
            }
        }

        internal fun computeDurationSeconds(startedAt: String?, endedAt: String?): Double? {
            if (startedAt.isNullOrBlank() || endedAt.isNullOrBlank()) return null
            val start = runCatching { Instant.parse(startedAt) }.getOrNull() ?: return null
            val end = runCatching { Instant.parse(endedAt) }.getOrNull() ?: return null
            val millis = Duration.between(start, end).toMillis()
            return if (millis >= 0) millis / 1000.0 else null
        }
    }
}
