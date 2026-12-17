package com.local.gitlabci.ui

import com.intellij.ide.BrowserUtil
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBPasswordField
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.FormBuilder
import com.local.gitlabci.api.CiProviderClient
import com.local.gitlabci.api.GitLabConnectionConfig
import com.local.gitlabci.auth.GitLabAccount
import com.local.gitlabci.auth.GitLabAccountManager
import com.local.gitlabci.model.GitLabUser
import com.local.gitlabci.model.GitProviderType
import java.awt.Dimension
import javax.net.ssl.SSLHandshakeException
import javax.swing.JComboBox
import javax.swing.JComponent

class GitLabAccountDialog(
    private val project: Project?,
    private val existingAccount: GitLabAccount? = null,
    suggestedInstanceUrl: String? = null,
    suggestedProvider: GitProviderType? = null
) : DialogWrapper(project) {

    private val accountManager = GitLabAccountManager.getInstance()
    private val apiClient = CiProviderClient()

    private val initialProvider = existingAccount?.provider
        ?: suggestedProvider
        ?: GitProviderType.inferFromHost(suggestedInstanceUrl)

    private val providerCombo = JComboBox(GitProviderType.entries.toTypedArray()).apply {
        selectedItem = initialProvider
    }

    private val urlField = JBTextField(
        existingAccount?.instanceUrl
            ?: suggestedInstanceUrl
            ?: if (initialProvider == GitProviderType.GITHUB) "https://github.com" else "https://gitlab.com"
    ).apply {
        preferredSize = Dimension(380, preferredSize.height)
    }

    private val tokenLabel = JBLabel()
    private val tokenField = JBPasswordField().apply {
        if (existingAccount != null) {
            text = accountManager.getToken(existingAccount.id)
        }
        preferredSize = Dimension(380, preferredSize.height)
    }

    private val trustSslCheckBox = JBCheckBox(
        "Trust self-signed / internal SSL certificates",
        existingAccount?.trustSelfSignedSsl ?: false
    )

    private val createTokenLink = ActionLink("Generate Personal Access Token...") {
        val provider = selectedProvider()
        val defaultBase = if (provider == GitProviderType.GITHUB) "https://github.com" else "https://gitlab.com"
        val base = GitLabAccount.normalizeInstanceUrl(urlField.text).ifBlank { defaultBase }
        val tokenUrl = when (provider) {
            GitProviderType.GITLAB ->
                "$base/-/user_settings/personal_access_tokens?name=IntelliJ+GitLab+CI+Manager&scopes=api"
            GitProviderType.GITHUB ->
                "$base/settings/tokens/new?description=IntelliJ+GitLab+CI+Manager&scopes=repo,workflow"
        }
        BrowserUtil.browse(tokenUrl)
    }

    var savedAccount: GitLabAccount? = null
        private set

    init {
        title = if (existingAccount == null) "Sign In to GitLab / GitHub" else "Edit Account"
        setOKButtonText(if (existingAccount == null) "Sign In" else "Save")
        providerCombo.addActionListener { onProviderChanged() }
        updateProviderHints()
        init()
    }

    private fun selectedProvider(): GitProviderType {
        return (providerCombo.selectedItem as? GitProviderType) ?: GitProviderType.GITLAB
    }

    private fun onProviderChanged() {
        val provider = selectedProvider()
        val currentUrl = urlField.text.trim().trimEnd('/')
        if (provider == GitProviderType.GITHUB && (currentUrl.isBlank() || currentUrl == "https://gitlab.com")) {
            urlField.text = "https://github.com"
        } else if (provider == GitProviderType.GITLAB && (currentUrl.isBlank() || currentUrl == "https://github.com")) {
            urlField.text = "https://gitlab.com"
        }
        updateProviderHints()
    }

    private fun updateProviderHints() {
        when (selectedProvider()) {
            GitProviderType.GITLAB -> {
                tokenLabel.text = "Personal Access Token (api scope):"
                createTokenLink.text = "Generate Personal Access Token on GitLab..."
            }
            GitProviderType.GITHUB -> {
                tokenLabel.text = "Personal Access Token (repo + workflow):"
                createTokenLink.text = "Generate Personal Access Token on GitHub..."
            }
        }
    }

    override fun createCenterPanel(): JComponent {
        return FormBuilder.createFormBuilder()
            .addLabeledComponent("Provider:", providerCombo, 1, false)
            .addLabeledComponent("Instance URL:", urlField, 1, false)
            .addLabeledComponent(tokenLabel, tokenField, 1, false)
            .addComponentToRightColumn(createTokenLink, 1)
            .addComponent(trustSslCheckBox, 4)
            .panel
    }

    override fun doOKAction() {
        val provider = selectedProvider()
        val rawUrl = urlField.text.trim()
        val normalizedUrl = GitLabAccount.normalizeInstanceUrl(rawUrl)
        val token = String(tokenField.password).trim()

        if (normalizedUrl.isBlank()) {
            setErrorText("Instance URL cannot be empty.", urlField)
            return
        }
        if (token.isBlank()) {
            setErrorText("Personal Access Token cannot be empty.", tokenField)
            return
        }

        val proxyHost = accountManager.state.proxyHost
        val proxyPort = accountManager.state.proxyPort
        val config = GitLabConnectionConfig(
            baseUrl = normalizedUrl,
            token = token,
            trustSelfSignedSsl = trustSslCheckBox.isSelected,
            proxyHost = proxyHost,
            proxyPort = proxyPort,
            provider = provider
        )

        var verifiedUser: GitLabUser? = null
        var verificationError: Throwable? = null

        val completed = ProgressManager.getInstance().runProcessWithProgressSynchronously(
            {
                try {
                    verifiedUser = apiClient.verifyUser(config)
                } catch (t: Throwable) {
                    verificationError = t
                }
            },
            "Verifying ${provider.displayName} Credentials...",
            true,
            project
        )

        if (!completed) {
            return
        }

        val err = verificationError
        if (err != null) {
            val sslHint = if (err is SSLHandshakeException || err.cause is SSLHandshakeException) {
                " (Try enabling 'Trust self-signed / internal SSL certificates')"
            } else {
                ""
            }
            setErrorText("Sign in failed: ${err.message ?: err.javaClass.simpleName}$sslHint")
            return
        }

        val user = verifiedUser
        val account = (existingAccount?.copy() ?: GitLabAccount()).apply {
            this.provider = provider
            instanceUrl = normalizedUrl
            username = user?.username.orEmpty()
            displayName = user?.name.orEmpty()
            trustSelfSignedSsl = trustSslCheckBox.isSelected
        }

        accountManager.addOrUpdateAccount(account, token)
        savedAccount = account
        super.doOKAction()
    }
}
