package com.local.gitlabci.api

import com.local.gitlabci.model.CiVariable
import com.local.gitlabci.model.CiWorkflow
import com.local.gitlabci.model.GitLabUser
import com.local.gitlabci.model.GitProviderType
import com.local.gitlabci.model.Job
import com.local.gitlabci.model.Pipeline

class CiProviderClient(
    private val gitLab: GitLabApiClient = GitLabApiClient(),
    private val gitHub: GitHubApiClient = GitHubApiClient()
) {

    fun verifyUser(config: GitLabConnectionConfig): GitLabUser {
        return when (config.provider) {
            GitProviderType.GITLAB -> gitLab.verifyUser(config)
            GitProviderType.GITHUB -> gitHub.verifyUser(config)
        }
    }

    fun listPipelines(
        config: GitLabConnectionConfig,
        projectPath: String,
        limit: Int = 25,
        ref: String? = null
    ): List<Pipeline> {
        return when (config.provider) {
            GitProviderType.GITLAB -> gitLab.listPipelines(config, projectPath, limit, ref)
            GitProviderType.GITHUB -> gitHub.listWorkflowRuns(config, projectPath, limit, ref)
        }
    }

    fun listPipelineJobs(config: GitLabConnectionConfig, projectPath: String, pipelineId: Long): List<Job> {
        return when (config.provider) {
            GitProviderType.GITLAB -> gitLab.listPipelineJobs(config, projectPath, pipelineId)
            GitProviderType.GITHUB -> gitHub.listRunJobs(config, projectPath, pipelineId)
        }
    }

    fun getJob(config: GitLabConnectionConfig, projectPath: String, jobId: Long): Job {
        return when (config.provider) {
            GitProviderType.GITLAB -> gitLab.getJob(config, projectPath, jobId)
            GitProviderType.GITHUB -> gitHub.getJob(config, projectPath, jobId)
        }
    }

    fun getJobTrace(config: GitLabConnectionConfig, projectPath: String, jobId: Long): String {
        return when (config.provider) {
            GitProviderType.GITLAB -> gitLab.getJobTrace(config, projectPath, jobId)
            GitProviderType.GITHUB -> gitHub.getJobLogs(config, projectPath, jobId)
        }
    }

    fun listTriggerableWorkflows(config: GitLabConnectionConfig, projectPath: String): List<CiWorkflow> {
        return when (config.provider) {
            GitProviderType.GITLAB -> emptyList()
            GitProviderType.GITHUB -> gitHub.listWorkflows(config, projectPath)
        }
    }

    fun triggerPipelineOrWorkflow(
        config: GitLabConnectionConfig,
        projectPath: String,
        ref: String,
        variables: List<CiVariable> = emptyList(),
        workflowIdOrFile: String? = null
    ): Pipeline? {
        return when (config.provider) {
            GitProviderType.GITLAB -> gitLab.createPipeline(config, projectPath, ref, variables)
            GitProviderType.GITHUB -> {
                val workflow = workflowIdOrFile?.trim()?.takeIf { it.isNotBlank() }
                    ?: throw IllegalStateException("Select a GitHub workflow to dispatch.")
                gitHub.dispatchWorkflow(config, projectPath, workflow, ref, variables)
                null
            }
        }
    }

    fun retryPipeline(config: GitLabConnectionConfig, projectPath: String, pipelineId: Long): Pipeline? {
        return when (config.provider) {
            GitProviderType.GITLAB -> gitLab.retryPipeline(config, projectPath, pipelineId)
            GitProviderType.GITHUB -> {
                gitHub.rerunWorkflow(config, projectPath, pipelineId)
                null
            }
        }
    }

    fun cancelPipeline(config: GitLabConnectionConfig, projectPath: String, pipelineId: Long): Pipeline? {
        return when (config.provider) {
            GitProviderType.GITLAB -> gitLab.cancelPipeline(config, projectPath, pipelineId)
            GitProviderType.GITHUB -> {
                gitHub.cancelWorkflow(config, projectPath, pipelineId)
                null
            }
        }
    }

    fun retryJob(config: GitLabConnectionConfig, projectPath: String, jobId: Long): Job? {
        return when (config.provider) {
            GitProviderType.GITLAB -> gitLab.retryJob(config, projectPath, jobId)
            GitProviderType.GITHUB -> {
                gitHub.rerunJob(config, projectPath, jobId)
                runCatching { gitHub.getJob(config, projectPath, jobId) }.getOrNull()
            }
        }
    }

    fun cancelJob(config: GitLabConnectionConfig, projectPath: String, jobId: Long, runId: Long?): Job? {
        return when (config.provider) {
            GitProviderType.GITLAB -> gitLab.cancelJob(config, projectPath, jobId)
            GitProviderType.GITHUB -> {
                val targetRunId = runId
                    ?: gitHub.getJob(config, projectPath, jobId).runId
                    ?: throw IllegalStateException("Cannot determine workflow run ID to abort job #$jobId.")
                gitHub.cancelWorkflow(config, projectPath, targetRunId)
                runCatching { gitHub.getJob(config, projectPath, jobId) }.getOrNull()
            }
        }
    }

    fun playJob(config: GitLabConnectionConfig, projectPath: String, jobId: Long): Job {
        return when (config.provider) {
            GitProviderType.GITLAB -> gitLab.playJob(config, projectPath, jobId)
            GitProviderType.GITHUB -> throw UnsupportedOperationException("GitHub Actions jobs cannot be played manually.")
        }
    }
}
