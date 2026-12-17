package com.local.gitlabci.model

import com.google.gson.annotations.SerializedName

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
    val user: GitLabUser? = null
)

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
    @SerializedName("allow_failure") val allowFailure: Boolean = false
)

data class CiVariable(
    val key: String,
    val value: String,
    @SerializedName("variable_type") val variableType: String = "env_var"
)

data class CreatePipelineRequest(
    val ref: String,
    val variables: List<CiVariable> = emptyList()
)
