package com.local.gitlabci.ui

import com.intellij.ide.BrowserUtil
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBPasswordField
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.FormBuilder
import com.local.gitlabci.api.GitLabApiClient
import com.local.gitlabci.api.GitLabConnectionConfig
import com.local.gitlabci.auth.GitLabAccount
import com.local.gitlabci.auth.GitLabAccountManager
import com.local.gitlabci.model.GitLabUser
import java.awt.Dimension
import javax.net.ssl.SSLHandshakeException
import javax.swing.JComponent

class GitLabAccountDialog(
    private val project: Project?,
    private val existingAccount: GitLabAccount? = null,
    suggestedInstanceUrl: String? = null
) : DialogWrapper(project) {

    private val accountManager = GitLabAccountManager.getInstance()
    private val apiClient = GitLabApiClient()

    private val urlField = JBTextField(
        existingAccount?.instanceUrl ?: suggestedInstanceUrl ?: "https://gitlab.com"
    ).apply {
        preferredSize = Dimension(380, preferredSize.height)
    }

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

    private val createTokenLink = ActionLink("Generate Personal Access Token on GitLab...") {
        val base = GitLabAccount.normalizeInstanceUrl(urlField.text).ifBlank { "https://gitlab.com" }
        val tokenUrl = "$base/-/user_settings/personal_access_tokens?name=IntelliJ+GitLab+CI+Manager&scopes=api"
        BrowserUtil.browse(tokenUrl)
    }

    var savedAccount: GitLabAccount? = null
        private set

    init {
        title = if (existingAccount == null) "Sign In to GitLab" else "Edit GitLab Account"
        setOKButtonText(if (existingAccount == null) "Sign In" else "Save")
        init()
    }

    override fun createCenterPanel(): JComponent {
        return FormBuilder.createFormBuilder()
            .addLabeledComponent("GitLab Instance URL:", urlField, 1, false)
            .addLabeledComponent("Personal Access Token (api scope):", tokenField, 1, false)
            .addComponentToRightColumn(createTokenLink, 1)
            .addComponent(trustSslCheckBox, 4)
            .panel
    }

    override fun doOKAction() {
        val rawUrl = urlField.text.trim()
        val normalizedUrl = GitLabAccount.normalizeInstanceUrl(rawUrl)
        val token = String(tokenField.password).trim()

        if (normalizedUrl.isBlank()) {
            setErrorText("GitLab Instance URL cannot be empty.", urlField)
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
            proxyPort = proxyPort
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
            "Verifying GitLab Credentials...",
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
