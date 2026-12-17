package com.local.gitlabci.api

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.local.gitlabci.auth.GitLabAccount
import com.local.gitlabci.auth.GitLabAccountManager
import com.local.gitlabci.model.CiVariable
import com.local.gitlabci.model.CreatePipelineRequest
import com.local.gitlabci.model.GitLabProject
import com.local.gitlabci.model.GitLabUser
import com.local.gitlabci.model.Job
import com.local.gitlabci.model.Pipeline
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ProxySelector
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

data class GitLabConnectionConfig(
    val baseUrl: String,
    val token: String,
    val trustSelfSignedSsl: Boolean = false,
    val proxyHost: String = "",
    val proxyPort: Int = 0
) {
    companion object {
        fun fromAccount(account: GitLabAccount, accountManager: GitLabAccountManager): GitLabConnectionConfig {
            val s = accountManager.state
            return GitLabConnectionConfig(
                baseUrl = account.normalizedUrl(),
                token = accountManager.getToken(account.id),
                trustSelfSignedSsl = account.trustSelfSignedSsl,
                proxyHost = s.proxyHost,
                proxyPort = s.proxyPort
            )
        }
    }
}

class GitLabApiClient {

    private data class ClientCacheKey(
        val trustSelfSignedSsl: Boolean,
        val proxyHost: String,
        val proxyPort: Int
    )

    private val gson = Gson()
    private val clients = ConcurrentHashMap<ClientCacheKey, HttpClient>()

    private fun getClient(config: GitLabConnectionConfig): HttpClient {
        val key = ClientCacheKey(
            trustSelfSignedSsl = config.trustSelfSignedSsl,
            proxyHost = config.proxyHost.trim(),
            proxyPort = config.proxyPort
        )
        return clients.computeIfAbsent(key) { buildClient(it) }
    }

    private fun buildClient(key: ClientCacheKey): HttpClient {
        val builder = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15))
            .followRedirects(HttpClient.Redirect.NORMAL)

        if (key.trustSelfSignedSsl) {
            val trustAll = arrayOf<TrustManager>(object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<X509Certificate>?, authType: String?) {}
                override fun checkServerTrusted(chain: Array<X509Certificate>?, authType: String?) {}
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            })
            val sslContext = SSLContext.getInstance("TLS")
            sslContext.init(null, trustAll, SecureRandom())
            builder.sslContext(sslContext)
        }

        if (key.proxyHost.isNotBlank() && key.proxyPort > 0) {
            builder.proxy(ProxySelector.of(InetSocketAddress(key.proxyHost, key.proxyPort)))
        }

        return builder.build()
    }

    private fun normalizedBaseUrl(config: GitLabConnectionConfig): String {
        val base = GitLabAccount.normalizeInstanceUrl(config.baseUrl)
        if (base.isBlank()) throw IllegalStateException("GitLab Instance URL is not configured.")
        return base
    }

    private fun baseUrlAndProject(config: GitLabConnectionConfig, projectIdOrPath: String): Pair<String, String> {
        val base = normalizedBaseUrl(config)
        val trimmedProject = projectIdOrPath.trim()
        if (trimmedProject.isBlank()) throw IllegalStateException("GitLab Project ID or path is not configured.")
        val encoded = URLEncoder.encode(trimmedProject, StandardCharsets.UTF_8)
        return base to encoded
    }

    private fun newRequest(config: GitLabConnectionConfig, url: String): HttpRequest.Builder {
        val token = config.token.trim()
        if (token.isBlank()) throw IllegalStateException("GitLab Personal Access Token is missing for ${config.baseUrl}.")
        return HttpRequest.newBuilder()
            .uri(URI.create(url))
            .timeout(Duration.ofSeconds(30))
            .header("PRIVATE-TOKEN", token)
            .header("Accept", "application/json")
    }

    private fun send(config: GitLabConnectionConfig, request: HttpRequest): HttpResponse<String> {
        val response = getClient(config).send(request, HttpResponse.BodyHandlers.ofString())
        if (response.statusCode() !in 200..299) {
            throw IOException("GitLab API HTTP ${response.statusCode()}: ${response.body()}")
        }
        return response
    }

    fun verifyUser(config: GitLabConnectionConfig): GitLabUser {
        val base = normalizedBaseUrl(config)
        val req = newRequest(config, "$base/api/v4/user").GET().build()
        return gson.fromJson(send(config, req).body(), GitLabUser::class.java)
    }

    fun getProject(config: GitLabConnectionConfig, projectIdOrPath: String): GitLabProject {
        val (base, encoded) = baseUrlAndProject(config, projectIdOrPath)
        val req = newRequest(config, "$base/api/v4/projects/$encoded").GET().build()
        return gson.fromJson(send(config, req).body(), GitLabProject::class.java)
    }

    fun listPipelines(
        config: GitLabConnectionConfig,
        projectIdOrPath: String,
        limit: Int = 25,
        ref: String? = null
    ): List<Pipeline> {
        val (base, encoded) = baseUrlAndProject(config, projectIdOrPath)
        val safeLimit = limit.coerceIn(1, 100)
        val refQuery = ref?.takeIf { it.isNotBlank() }?.let {
            "&ref=${URLEncoder.encode(it, StandardCharsets.UTF_8)}"
        } ?: ""
        val req = newRequest(config, "$base/api/v4/projects/$encoded/pipelines?per_page=$safeLimit$refQuery")
            .GET()
            .build()
        val body = send(config, req).body()
        val type = object : TypeToken<List<Pipeline>>() {}.type
        return gson.fromJson(body, type) ?: emptyList()
    }

    fun listPipelineJobs(config: GitLabConnectionConfig, projectIdOrPath: String, pipelineId: Long): List<Job> {
        val (base, encoded) = baseUrlAndProject(config, projectIdOrPath)
        val req = newRequest(config, "$base/api/v4/projects/$encoded/pipelines/$pipelineId/jobs?per_page=100")
            .GET()
            .build()
        val body = send(config, req).body()
        val type = object : TypeToken<List<Job>>() {}.type
        return gson.fromJson(body, type) ?: emptyList()
    }

    fun getJobTrace(config: GitLabConnectionConfig, projectIdOrPath: String, jobId: Long): String {
        val (base, encoded) = baseUrlAndProject(config, projectIdOrPath)
        val req = newRequest(config, "$base/api/v4/projects/$encoded/jobs/$jobId/trace").GET().build()
        return send(config, req).body()
    }

    fun createPipeline(
        config: GitLabConnectionConfig,
        projectIdOrPath: String,
        ref: String,
        variables: List<CiVariable> = emptyList()
    ): Pipeline {
        val (base, encoded) = baseUrlAndProject(config, projectIdOrPath)
        val payload = gson.toJson(CreatePipelineRequest(ref = ref.trim(), variables = variables))
        val req = newRequest(config, "$base/api/v4/projects/$encoded/pipeline")
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(payload))
            .build()
        return gson.fromJson(send(config, req).body(), Pipeline::class.java)
    }

    fun retryPipeline(config: GitLabConnectionConfig, projectIdOrPath: String, pipelineId: Long): Pipeline {
        val (base, encoded) = baseUrlAndProject(config, projectIdOrPath)
        val req = newRequest(config, "$base/api/v4/projects/$encoded/pipelines/$pipelineId/retry")
            .POST(HttpRequest.BodyPublishers.noBody())
            .build()
        return gson.fromJson(send(config, req).body(), Pipeline::class.java)
    }

    fun cancelPipeline(config: GitLabConnectionConfig, projectIdOrPath: String, pipelineId: Long): Pipeline {
        val (base, encoded) = baseUrlAndProject(config, projectIdOrPath)
        val req = newRequest(config, "$base/api/v4/projects/$encoded/pipelines/$pipelineId/cancel")
            .POST(HttpRequest.BodyPublishers.noBody())
            .build()
        return gson.fromJson(send(config, req).body(), Pipeline::class.java)
    }

    fun retryJob(config: GitLabConnectionConfig, projectIdOrPath: String, jobId: Long): Job {
        val (base, encoded) = baseUrlAndProject(config, projectIdOrPath)
        val req = newRequest(config, "$base/api/v4/projects/$encoded/jobs/$jobId/retry")
            .POST(HttpRequest.BodyPublishers.noBody())
            .build()
        return gson.fromJson(send(config, req).body(), Job::class.java)
    }

    fun cancelJob(config: GitLabConnectionConfig, projectIdOrPath: String, jobId: Long): Job {
        val (base, encoded) = baseUrlAndProject(config, projectIdOrPath)
        val req = newRequest(config, "$base/api/v4/projects/$encoded/jobs/$jobId/cancel")
            .POST(HttpRequest.BodyPublishers.noBody())
            .build()
        return gson.fromJson(send(config, req).body(), Job::class.java)
    }

    fun playJob(config: GitLabConnectionConfig, projectIdOrPath: String, jobId: Long): Job {
        val (base, encoded) = baseUrlAndProject(config, projectIdOrPath)
        val req = newRequest(config, "$base/api/v4/projects/$encoded/jobs/$jobId/play")
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString("{}"))
            .build()
        return gson.fromJson(send(config, req).body(), Job::class.java)
    }
}
