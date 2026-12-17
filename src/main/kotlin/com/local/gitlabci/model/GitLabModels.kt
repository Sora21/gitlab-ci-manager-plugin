package com.local.gitlabci.model

import com.google.gson.annotations.SerializedName

enum class GitProviderType(val displayName: String) {
    GITLAB("GitLab"),
    GITHUB("GitHub");

    override fun toString(): String = displayName

    companion object {
        fun inferFromHost(hostOrUrl: String?): GitProviderType {
            val lower = hostOrUrl?.lowercase().orEmpty()
            return if ("github" in lower) GITHUB else GITLAB
        }
    }
}

data class Pipeline(
    val id: Long,
    val iid: Long? = null,
    val status: String,
    val ref: String,
    val sha: String,
    val source: String? = null,
    @SerializedName("web_url") val webUrl: String? = null,
    @SerializedName("created_at") val createdAt: String? = null,
    @SerializedName("updated_at") val updatedAt: String? = null,
    val duration: Double? = null,
    val user: GitLabUser? = null,
    val title: String? = null
) {
    fun displayTitle(): String = title?.takeIf { it.isNotBlank() } ?: "Pipeline #$id"
}

data class GitLabUser(
    val id: Long? = null,
    val name: String? = null,
    val username: String? = null,
    val email: String? = null,
    @SerializedName("web_url") val webUrl: String? = null
)

data class GitLabProject(
    val id: Long,
    val name: String,
    @SerializedName("path_with_namespace") val pathWithNamespace: String,
    @SerializedName("web_url") val webUrl: String? = null,
    @SerializedName("default_branch") val defaultBranch: String? = null
)

data class Job(
    val id: Long,
    val name: String,
    val stage: String,
    val status: String,
    val duration: Double? = null,
    @SerializedName("web_url") val webUrl: String? = null,
    @SerializedName("allow_failure") val allowFailure: Boolean = false,
    val runId: Long? = null
)

data class CiWorkflow(
    val id: Long,
    val name: String,
    val path: String
) {
    override fun toString(): String = "$name ($path)"
}

data class CiVariable(
    val key: String,
    val value: String,
    @SerializedName("variable_type") val variableType: String = "env_var"
)

data class CreatePipelineRequest(
    val ref: String,
    val variables: List<CiVariable> = emptyList()
)
