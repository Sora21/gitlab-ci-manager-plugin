package com.local.gitlabci.api

import com.local.gitlabci.auth.GitLabAccount
import com.local.gitlabci.auth.GitLabAccountManager
import com.local.gitlabci.model.GitProviderType
import java.net.InetSocketAddress
import java.net.ProxySelector
import java.net.http.HttpClient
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
    val proxyPort: Int = 0,
    val provider: GitProviderType = GitProviderType.GITLAB
) {
    companion object {
        fun fromAccount(account: GitLabAccount, accountManager: GitLabAccountManager): GitLabConnectionConfig {
            val s = accountManager.state
            return GitLabConnectionConfig(
                baseUrl = account.normalizedUrl(),
                token = accountManager.getToken(account.id),
                trustSelfSignedSsl = account.trustSelfSignedSsl,
                proxyHost = s.proxyHost,
                proxyPort = s.proxyPort,
                provider = account.provider
            )
        }
    }
}

internal object CiHttpClientFactory {

    private data class ClientCacheKey(
        val trustSelfSignedSsl: Boolean,
        val proxyHost: String,
        val proxyPort: Int,
        val followRedirects: Boolean
    )

    private val clients = ConcurrentHashMap<ClientCacheKey, HttpClient>()

    fun getClient(config: GitLabConnectionConfig, followRedirects: Boolean = true): HttpClient {
        val key = ClientCacheKey(
            trustSelfSignedSsl = config.trustSelfSignedSsl,
            proxyHost = config.proxyHost.trim(),
            proxyPort = config.proxyPort,
            followRedirects = followRedirects
        )
        return clients.computeIfAbsent(key) { buildClient(it) }
    }

    private fun buildClient(key: ClientCacheKey): HttpClient {
        val builder = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15))
            .followRedirects(if (key.followRedirects) HttpClient.Redirect.NORMAL else HttpClient.Redirect.NEVER)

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
}
