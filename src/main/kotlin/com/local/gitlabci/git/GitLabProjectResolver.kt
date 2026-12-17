package com.local.gitlabci.git

import com.intellij.openapi.project.Project
import com.local.gitlabci.auth.GitLabAccount
import com.local.gitlabci.auth.GitLabAccountManager
import com.local.gitlabci.model.GitProviderType
import com.local.gitlabci.settings.GitLabSettingsState
import java.nio.file.Path

data class ResolvedTarget(
    val account: GitLabAccount,
    val projectIdOrPath: String,
    val repo: DetectedGitRepo?,
    val remote: GitRemoteInfo?,
    val isManualOverride: Boolean
)

data class RepoMatch(
    val repo: DetectedGitRepo,
    val remote: GitRemoteInfo,
    val matchingAccounts: List<GitLabAccount>
) {
    fun projectPathFor(account: GitLabAccount): String {
        return remote.parsed.projectPathForInstance(account.basePathPrefix())
    }
}

sealed interface ResolutionResult {
    data class Connected(
        val active: ResolvedTarget,
        val allRepoCandidates: List<RepoMatch>,
        val detectedRepos: List<DetectedGitRepo>
    ) : ResolutionResult

    data class NeedsLogin(
        val suggestedProvider: GitProviderType,
        val suggestedInstanceUrl: String,
        val detectedProjectPath: String,
        val repo: DetectedGitRepo,
        val remote: GitRemoteInfo,
        val detectedRepos: List<DetectedGitRepo>
    ) : ResolutionResult

    data class NoAccountConfigured(
        val suggestedProvider: GitProviderType,
        val suggestedInstanceUrl: String?,
        val detectedProjectPath: String?,
        val detectedRepos: List<DetectedGitRepo>
    ) : ResolutionResult

    data class NoRemotesFound(
        val detectedRepos: List<DetectedGitRepo>
    ) : ResolutionResult

    data class NoGitRepoFound(
        val accountsCount: Int
    ) : ResolutionResult

    data class ManualConfigIncomplete(
        val message: String
    ) : ResolutionResult
}

object GitLabProjectResolver {

    fun resolveForProject(
        project: Project,
        accountManager: GitLabAccountManager = GitLabAccountManager.getInstance(),
        projectSettings: GitLabSettingsState = GitLabSettingsState.getInstance(project)
    ): ResolutionResult {
        accountManager.migrateLegacyProjectSettingsIfNeeded(project, projectSettings)

        val basePath = project.basePath?.let { Path.of(it) }
        val detectedRepos = if (basePath != null) {
            GitRepositoryDetector.detectRepositories(basePath)
        } else {
            emptyList()
        }

        return resolve(
            detectedRepos = detectedRepos,
            accounts = accountManager.getAccounts(),
            settings = projectSettings.state,
            hasToken = { accountId -> accountManager.getToken(accountId).isNotBlank() }
        )
    }

    fun resolve(
        detectedRepos: List<DetectedGitRepo>,
        accounts: List<GitLabAccount>,
        settings: GitLabSettingsState.State,
        hasToken: (String) -> Boolean = { true }
    ): ResolutionResult {
        // Explicit manual override or auto-detection disabled
        if (settings.manualOverrideEnabled || !settings.autoDetectFromGit) {
            return resolveManual(detectedRepos, accounts, settings, hasToken)
        }

        val repoMatches = findRepoMatches(detectedRepos, accounts)

        if (repoMatches.isNotEmpty()) {
            val selectedMatch = repoMatches.firstOrNull {
                settings.selectedRepoRoot.isNotBlank() &&
                    it.repo.rootPath.toString() == settings.selectedRepoRoot
            } ?: repoMatches.first()

            val selectedAccount = selectedMatch.matchingAccounts.firstOrNull {
                settings.selectedAccountId.isNotBlank() && it.id == settings.selectedAccountId
            } ?: selectedMatch.matchingAccounts.first()

            if (!hasToken(selectedAccount.id)) {
                return ResolutionResult.NeedsLogin(
                    suggestedProvider = selectedAccount.provider,
                    suggestedInstanceUrl = selectedAccount.normalizedUrl(),
                    detectedProjectPath = selectedMatch.projectPathFor(selectedAccount),
                    repo = selectedMatch.repo,
                    remote = selectedMatch.remote,
                    detectedRepos = detectedRepos
                )
            }

            val target = ResolvedTarget(
                account = selectedAccount,
                projectIdOrPath = selectedMatch.projectPathFor(selectedAccount),
                repo = selectedMatch.repo,
                remote = selectedMatch.remote,
                isManualOverride = false
            )
            return ResolutionResult.Connected(
                active = target,
                allRepoCandidates = repoMatches,
                detectedRepos = detectedRepos
            )
        }

        // Fallback to migrated manual project config if no .git matched (e.g. non-git directory)
        if (settings.manualProjectIdOrPath.isNotBlank() && settings.manualAccountId.isNotBlank()) {
            val account = accounts.firstOrNull { it.id == settings.manualAccountId }
            if (account != null && hasToken(account.id)) {
                return ResolutionResult.Connected(
                    active = ResolvedTarget(
                        account = account,
                        projectIdOrPath = settings.manualProjectIdOrPath.trim(),
                        repo = detectedRepos.firstOrNull(),
                        remote = null,
                        isManualOverride = true
                    ),
                    allRepoCandidates = emptyList(),
                    detectedRepos = detectedRepos
                )
            }
        }

        if (detectedRepos.isEmpty()) {
            return if (accounts.isEmpty()) {
                ResolutionResult.NoAccountConfigured(GitProviderType.GITLAB, null, null, emptyList())
            } else {
                ResolutionResult.NoGitRepoFound(accounts.size)
            }
        }

        val firstRemotePair = pickBestUnmatchedRemote(detectedRepos)
        if (accounts.isEmpty()) {
            val suggestedUrl = firstRemotePair?.second?.parsed?.suggestedInstanceUrl()
            return ResolutionResult.NoAccountConfigured(
                suggestedProvider = GitProviderType.inferFromHost(suggestedUrl),
                suggestedInstanceUrl = suggestedUrl,
                detectedProjectPath = firstRemotePair?.second?.parsed?.pathWithNamespace,
                detectedRepos = detectedRepos
            )
        }

        if (firstRemotePair == null) {
            return ResolutionResult.NoRemotesFound(detectedRepos)
        }

        val (repo, remote) = firstRemotePair
        val suggestedUrl = remote.parsed.suggestedInstanceUrl()
        return ResolutionResult.NeedsLogin(
            suggestedProvider = GitProviderType.inferFromHost(remote.parsed.host),
            suggestedInstanceUrl = suggestedUrl,
            detectedProjectPath = remote.parsed.pathWithNamespace,
            repo = repo,
            remote = remote,
            detectedRepos = detectedRepos
        )
    }

    private fun resolveManual(
        detectedRepos: List<DetectedGitRepo>,
        accounts: List<GitLabAccount>,
        settings: GitLabSettingsState.State,
        hasToken: (String) -> Boolean
    ): ResolutionResult {
        if (accounts.isEmpty()) {
            return ResolutionResult.ManualConfigIncomplete("No GitLab account configured. Sign in to a GitLab instance first.")
        }
        val account = accounts.firstOrNull { it.id == settings.manualAccountId }
            ?: accounts.singleOrNull()
            ?: return ResolutionResult.ManualConfigIncomplete("Select a GitLab account for manual project override in Settings.")
        if (!hasToken(account.id)) {
            return ResolutionResult.ManualConfigIncomplete("Personal Access Token is missing for ${account.label()}.")
        }
        val path = settings.manualProjectIdOrPath.trim()
        if (path.isBlank()) {
            return ResolutionResult.ManualConfigIncomplete("Enter a GitLab Project ID or path for manual override in Settings.")
        }
        return ResolutionResult.Connected(
            active = ResolvedTarget(
                account = account,
                projectIdOrPath = path,
                repo = detectedRepos.firstOrNull(),
                remote = null,
                isManualOverride = true
            ),
            allRepoCandidates = findRepoMatches(detectedRepos, accounts),
            detectedRepos = detectedRepos
        )
    }

    private fun findRepoMatches(
        detectedRepos: List<DetectedGitRepo>,
        accounts: List<GitLabAccount>
    ): List<RepoMatch> {
        if (accounts.isEmpty()) return emptyList()
        val matches = mutableListOf<RepoMatch>()
        for (repo in detectedRepos) {
            for (remote in repo.remotes) {
                val matchedAccounts = matchAccountsForRemote(remote.parsed, accounts)
                if (matchedAccounts.isNotEmpty()) {
                    matches.add(RepoMatch(repo = repo, remote = remote, matchingAccounts = matchedAccounts))
                    break
                }
            }
        }
        return matches
    }

    private fun matchAccountsForRemote(
        parsed: ParsedGitRemote,
        accounts: List<GitLabAccount>
    ): List<GitLabAccount> {
        val hostMatches = accounts.filter { it.host() == parsed.host }
        if (hostMatches.isEmpty()) return emptyList()
        val httpPort = parsed.httpPort() ?: return hostMatches
        val portMatches = hostMatches.filter { account ->
            val accountPort = account.port()
            accountPort == null || accountPort == httpPort
        }
        return portMatches.ifEmpty { hostMatches }
    }

    private fun pickBestUnmatchedRemote(detectedRepos: List<DetectedGitRepo>): Pair<DetectedGitRepo, GitRemoteInfo>? {
        val allPairs = detectedRepos.flatMap { repo -> repo.remotes.map { remote -> repo to remote } }
        if (allPairs.isEmpty()) return null
        return allPairs.firstOrNull { (_, remote) ->
            val h = remote.parsed.host
            h.contains("gitlab", ignoreCase = true) || h.contains("github", ignoreCase = true)
        } ?: allPairs.first()
    }
}
