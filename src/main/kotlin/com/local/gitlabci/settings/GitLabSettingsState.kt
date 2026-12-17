package com.local.gitlabci.settings

import com.intellij.credentialStore.CredentialAttributes
import com.intellij.credentialStore.generateServiceName
import com.intellij.ide.passwordSafe.PasswordSafe
import com.intellij.openapi.components.*
import com.intellij.openapi.project.Project

@Service(Service.Level.PROJECT)
@State(
    name = "GitLabCiManagerSettings",
    storages = [Storage("gitlabCiManager.xml")]
)
class GitLabSettingsState(private val project: Project) :
    PersistentStateComponent<GitLabSettingsState.State> {

    data class State(
        var autoDetectFromGit: Boolean = true,
        var selectedRepoRoot: String = "",
        var selectedAccountId: String = "",
        var manualOverrideEnabled: Boolean = false,
        var manualAccountId: String = "",
        var manualProjectIdOrPath: String = "",
        // Legacy fields preserved only for one-time migration from v1.0.0
        var gitlabUrl: String = "https://gitlab.example.com",
        var projectIdOrPath: String = "",
        var trustSelfSignedSsl: Boolean = false,
        var proxyHost: String = "",
        var proxyPort: Int = 0,
        var pipelinesLimit: Int = 25,
        var legacyMigrated: Boolean = false
    )

    private var state = State()

    override fun getState(): State = state

    override fun loadState(state: State) {
        this.state = state
    }

    fun getLegacyToken(): String {
        val attributes = CredentialAttributes(
            generateServiceName("GitLabCiManager", "token:${project.locationHash}")
        )
        return PasswordSafe.instance.getPassword(attributes) ?: ""
    }

    companion object {
        fun getInstance(project: Project): GitLabSettingsState = project.service()
    }
}
