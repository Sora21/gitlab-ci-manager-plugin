package com.local.gitlabci.auth

import com.intellij.credentialStore.CredentialAttributes
import com.intellij.credentialStore.Credentials
import com.intellij.credentialStore.generateServiceName
import com.intellij.ide.passwordSafe.PasswordSafe
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.*
import com.intellij.openapi.project.Project
import com.intellij.util.messages.Topic
import com.local.gitlabci.model.GitProviderType
import com.local.gitlabci.settings.GitLabSettingsState
import java.net.URI
import java.util.UUID

data class GitLabAccount(
    var id: String = UUID.randomUUID().toString(),
    var provider: GitProviderType = GitProviderType.GITLAB,
    var instanceUrl: String = "https://gitlab.com",
    var username: String = "",
    var displayName: String = "",
    var trustSelfSignedSsl: Boolean = false
) {
    fun normalizedUrl(): String = normalizeInstanceUrl(instanceUrl)

    fun parsedUri(): URI? = runCatching { URI(normalizedUrl()) }.getOrNull()

    fun host(): String? = parsedUri()?.host?.lowercase()

    fun port(): Int? = parsedUri()?.port?.takeIf { it > 0 }

    /**
     * If GitLab is hosted under a relative URL root (e.g. https://company.com/gitlab),
     * returns "gitlab" without leading/trailing slashes.
     */
    fun basePathPrefix(): String = parsedUri()?.path?.trim('/') ?: ""

    fun label(): String {
        val host = host() ?: normalizedUrl()
        val userPart = if (username.isNotBlank()) "@$username" else host
        return if (username.isNotBlank()) "$userPart ($host)" else host
    }

    companion object {
        fun normalizeInstanceUrl(raw: String): String {
            val trimmed = raw.trim().trimEnd('/')
            if (trimmed.isBlank()) return ""
            return if (trimmed.contains("://")) trimmed else "https://$trimmed"
        }
    }
}

fun interface GitLabAccountsListener {
    fun onAccountsChanged()
}

@Service(Service.Level.APP)
@State(
    name = "GitLabCiManagerAccounts",
    storages = [Storage("gitlabCiManagerAccounts.xml")]
)
class GitLabAccountManager : PersistentStateComponent<GitLabAccountManager.State> {

    data class State(
        var accounts: MutableList<GitLabAccount> = mutableListOf(),
        var proxyHost: String = "",
        var proxyPort: Int = 0,
        var pipelinesLimit: Int = 25
    )

    private var state = State()

    override fun getState(): State = state

    override fun loadState(state: State) {
        this.state = state
    }

    fun getAccounts(): List<GitLabAccount> = state.accounts.map { it.copy() }

    fun findAccountById(id: String?): GitLabAccount? {
        if (id.isNullOrBlank()) return null
        return state.accounts.firstOrNull { it.id == id }?.copy()
    }

    fun addOrUpdateAccount(account: GitLabAccount, token: String?) {
        val normalized = account.copy(
            instanceUrl = GitLabAccount.normalizeInstanceUrl(account.instanceUrl),
            username = account.username.trim(),
            displayName = account.displayName.trim()
        )
        val idx = state.accounts.indexOfFirst { it.id == normalized.id }
        if (idx >= 0) {
            state.accounts[idx] = normalized
        } else {
            state.accounts.add(normalized)
        }
        if (token != null) {
            setToken(normalized.id, token)
        }
        notifyAccountsChanged()
    }

    fun removeAccount(accountId: String) {
        val removed = state.accounts.removeIf { it.id == accountId }
        setToken(accountId, "")
        if (removed) {
            notifyAccountsChanged()
        }
    }

    fun updateGlobalNetworkSettings(proxyHost: String, proxyPort: Int, pipelinesLimit: Int) {
        state.proxyHost = proxyHost.trim()
        state.proxyPort = proxyPort.coerceAtLeast(0)
        state.pipelinesLimit = pipelinesLimit.coerceIn(1, 100)
        notifyAccountsChanged()
    }

    private fun credentialAttributes(accountId: String): CredentialAttributes {
        return CredentialAttributes(
            generateServiceName("GitLabCiManager", "account:$accountId")
        )
    }

    fun getToken(accountId: String): String {
        return PasswordSafe.instance.getPassword(credentialAttributes(accountId)) ?: ""
    }

    fun setToken(accountId: String, token: String) {
        val attributes = credentialAttributes(accountId)
        if (token.isBlank()) {
            PasswordSafe.instance.set(attributes, null)
        } else {
            PasswordSafe.instance.set(attributes, Credentials("gitlab-pat", token.trim()))
        }
    }

    /**
     * Finds all saved accounts matching a parsed Git remote host (and optional HTTP/HTTPS port).
     * SSH remotes (e.g. git@host:path or ssh://git@host:2222/path) match by hostname regardless of SSH port.
     */
    fun findMatchingAccounts(remoteHost: String, remoteHttpPort: Int? = null): List<GitLabAccount> {
        val targetHost = remoteHost.lowercase()
        val hostMatches = state.accounts.filter { it.host() == targetHost }
        if (hostMatches.isEmpty() || remoteHttpPort == null) {
            return hostMatches.map { it.copy() }
        }
        val exactPortMatches = hostMatches.filter { account ->
            val accountPort = account.port()
            accountPort == null || accountPort == remoteHttpPort
        }
        return (if (exactPortMatches.isNotEmpty()) exactPortMatches else hostMatches).map { it.copy() }
    }

    fun migrateLegacyProjectSettingsIfNeeded(project: Project, projectSettings: GitLabSettingsState) {
        val ps = projectSettings.state
        if (ps.legacyMigrated) return

        val legacyToken = projectSettings.getLegacyToken()
        val legacyUrl = GitLabAccount.normalizeInstanceUrl(ps.gitlabUrl)
        val isMeaningfulLegacyUrl = legacyUrl.isNotBlank() && legacyUrl != "https://gitlab.example.com"

        if (legacyToken.isNotBlank() && isMeaningfulLegacyUrl) {
            val existing = state.accounts.firstOrNull {
                it.normalizedUrl().equals(legacyUrl, ignoreCase = true)
            }
            val accountId = if (existing != null) {
                existing.id
            } else {
                val created = GitLabAccount(
                    instanceUrl = legacyUrl,
                    trustSelfSignedSsl = ps.trustSelfSignedSsl
                )
                state.accounts.add(created)
                setToken(created.id, legacyToken)
                created.id
            }

            if (state.proxyHost.isBlank() && ps.proxyHost.isNotBlank()) {
                state.proxyHost = ps.proxyHost
                state.proxyPort = ps.proxyPort
            }
            if (ps.pipelinesLimit in 1..100 && state.pipelinesLimit == 25) {
                state.pipelinesLimit = ps.pipelinesLimit
            }
            if (ps.projectIdOrPath.isNotBlank() && ps.manualProjectIdOrPath.isBlank()) {
                ps.manualProjectIdOrPath = ps.projectIdOrPath
                ps.manualAccountId = accountId
            }
            notifyAccountsChanged()
        }

        ps.legacyMigrated = true
    }

    fun notifyAccountsChanged() {
        ApplicationManager.getApplication()?.messageBus
            ?.syncPublisher(GITLAB_ACCOUNTS_CHANGED_TOPIC)
            ?.onAccountsChanged()
    }

    companion object {
        val GITLAB_ACCOUNTS_CHANGED_TOPIC: Topic<GitLabAccountsListener> = Topic.create(
            "GitLab CI Manager Accounts Changed",
            GitLabAccountsListener::class.java
        )

        fun getInstance(): GitLabAccountManager = ApplicationManager.getApplication().service()
    }
}
