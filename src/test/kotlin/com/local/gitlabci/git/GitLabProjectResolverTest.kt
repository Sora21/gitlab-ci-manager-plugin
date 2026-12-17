package com.local.gitlabci.git

import com.local.gitlabci.auth.GitLabAccount
import com.local.gitlabci.model.GitProviderType
import com.local.gitlabci.settings.GitLabSettingsState
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Path

class GitLabProjectResolverTest {

    private fun fakeRepo(
        name: String,
        remoteUrl: String,
        branch: String = "main",
        remoteName: String = "origin"
    ): DetectedGitRepo {
        val parsed = GitRemoteUrlParser.parse(remoteUrl)!!
        return DetectedGitRepo(
            rootPath = Path.of("/tmp/$name"),
            displayName = name,
            currentBranch = branch,
            remotes = listOf(GitRemoteInfo(remoteName, remoteUrl, parsed))
        )
    }

    @Test
    fun `automatically matches ssh remote to signed-in https gitlab account`() {
        val account = GitLabAccount(
            id = "acc-1",
            instanceUrl = "https://gitlab.company.com",
            username = "jdoe"
        )
        val repo = fakeRepo("payments", "git@gitlab.company.com:fin/payments.git", branch = "dev")

        val result = GitLabProjectResolver.resolve(
            detectedRepos = listOf(repo),
            accounts = listOf(account),
            settings = GitLabSettingsState.State(),
            hasToken = { true }
        )

        assertTrue(result is ResolutionResult.Connected)
        val connected = result as ResolutionResult.Connected
        assertEquals("fin/payments", connected.active.projectIdOrPath)
        assertEquals("acc-1", connected.active.account.id)
        assertEquals("dev", connected.active.repo?.currentBranch)
        assertFalse(connected.active.isManualOverride)
    }

    @Test
    fun `prompts login with suggested url when remote host has no signed-in account`() {
        val gitlabComAccount = GitLabAccount(id = "acc-com", instanceUrl = "https://gitlab.com", username = "user")
        val corpRepo = fakeRepo("internal-api", "git@gitlab.corp.local:platform/internal-api.git")

        val result = GitLabProjectResolver.resolve(
            detectedRepos = listOf(corpRepo),
            accounts = listOf(gitlabComAccount),
            settings = GitLabSettingsState.State(),
            hasToken = { true }
        )

        assertTrue(result is ResolutionResult.NeedsLogin)
        val needsLogin = result as ResolutionResult.NeedsLogin
        assertEquals(GitProviderType.GITLAB, needsLogin.suggestedProvider)
        assertEquals("https://gitlab.corp.local", needsLogin.suggestedInstanceUrl)
        assertEquals("platform/internal-api", needsLogin.detectedProjectPath)
    }

    @Test
    fun `returns NoAccountConfigured with prefilled suggestion when no accounts exist`() {
        val repo = fakeRepo("web", "https://gitlab.example.org/frontend/web.git")

        val result = GitLabProjectResolver.resolve(
            detectedRepos = listOf(repo),
            accounts = emptyList(),
            settings = GitLabSettingsState.State()
        )

        assertTrue(result is ResolutionResult.NoAccountConfigured)
        val noAccount = result as ResolutionResult.NoAccountConfigured
        assertEquals(GitProviderType.GITLAB, noAccount.suggestedProvider)
        assertEquals("https://gitlab.example.org", noAccount.suggestedInstanceUrl)
        assertEquals("frontend/web", noAccount.detectedProjectPath)
    }

    @Test
    fun `supports selecting specific repo in multi-repo workspace`() {
        val account = GitLabAccount(id = "acc-1", instanceUrl = "https://gitlab.com", username = "dev")
        val repoA = fakeRepo("repo-a", "git@gitlab.com:org/repo-a.git")
        val repoB = fakeRepo("repo-b", "git@gitlab.com:org/repo-b.git")
        val settings = GitLabSettingsState.State(selectedRepoRoot = repoB.rootPath.toString())

        val result = GitLabProjectResolver.resolve(
            detectedRepos = listOf(repoA, repoB),
            accounts = listOf(account),
            settings = settings,
            hasToken = { true }
        )

        assertTrue(result is ResolutionResult.Connected)
        val connected = result as ResolutionResult.Connected
        assertEquals("org/repo-b", connected.active.projectIdOrPath)
        assertEquals(2, connected.allRepoCandidates.size)
    }

    @Test
    fun `infers github provider when github remote has no account`() {
        val ghRepo = fakeRepo("actions-demo", "git@github.com:octocat/hello-world.git")

        val result = GitLabProjectResolver.resolve(
            detectedRepos = listOf(ghRepo),
            accounts = emptyList(),
            settings = GitLabSettingsState.State()
        )

        assertTrue(result is ResolutionResult.NoAccountConfigured)
        val noAccount = result as ResolutionResult.NoAccountConfigured
        assertEquals(GitProviderType.GITHUB, noAccount.suggestedProvider)
        assertEquals("https://github.com", noAccount.suggestedInstanceUrl)
        assertEquals("octocat/hello-world", noAccount.detectedProjectPath)
    }

    @Test
    fun `matches github remote to saved github account`() {
        val ghAccount = GitLabAccount(
            id = "gh-1",
            provider = GitProviderType.GITHUB,
            instanceUrl = "https://github.com",
            username = "octocat"
        )
        val ghRepo = fakeRepo("actions-demo", "https://github.com/octocat/hello-world.git", branch = "main")

        val result = GitLabProjectResolver.resolve(
            detectedRepos = listOf(ghRepo),
            accounts = listOf(ghAccount),
            settings = GitLabSettingsState.State(),
            hasToken = { true }
        )

        assertTrue(result is ResolutionResult.Connected)
        val connected = result as ResolutionResult.Connected
        assertEquals(GitProviderType.GITHUB, connected.active.account.provider)
        assertEquals("octocat/hello-world", connected.active.projectIdOrPath)
    }
}
