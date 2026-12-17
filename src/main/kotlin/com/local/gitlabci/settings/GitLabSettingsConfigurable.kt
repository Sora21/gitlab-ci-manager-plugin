package com.local.gitlabci.settings

import com.intellij.openapi.options.Configurable
import com.intellij.openapi.project.Project
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextField
import com.intellij.ui.table.JBTable
import com.intellij.util.ui.FormBuilder
import com.local.gitlabci.auth.GitLabAccount
import com.local.gitlabci.auth.GitLabAccountManager
import com.local.gitlabci.git.GitLabProjectResolver
import com.local.gitlabci.git.ResolutionResult
import com.local.gitlabci.ui.GitLabAccountDialog
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.FlowLayout
import javax.swing.*
import javax.swing.table.DefaultTableModel

class GitLabSettingsConfigurable(private val project: Project) : Configurable {

    private val accountManager = GitLabAccountManager.getInstance()
    private val projectSettings = GitLabSettingsState.getInstance(project)

    private var accountsSnapshot: List<GitLabAccount> = emptyList()

    private val accountsModel = object : DefaultTableModel(
        arrayOf("Provider", "Username", "Instance URL", "Self-Signed SSL"), 0
    ) {
        override fun isCellEditable(row: Int, column: Int) = false
    }

    private val accountsTable = JBTable(accountsModel).apply {
        selectionModel.selectionMode = ListSelectionModel.SINGLE_SELECTION
    }

    private val proxyHostField = JBTextField()
    private val proxyPortField = JBTextField()
    private val limitField = JBTextField()

    private val autoDetectCheckBox = JBCheckBox("Automatically detect GitLab / GitHub repository from .git remotes")
    private val detectedStatusLabel = JBLabel()
    private val manualOverrideCheckBox = JBCheckBox("Override repository manually for this workspace")
    private val manualAccountCombo = JComboBox<AccountOption>()
    private val manualProjectField = JBTextField()

    private var panel: JPanel? = null

    private data class AccountOption(val account: GitLabAccount) {
        override fun toString(): String = account.label()
    }

    override fun getDisplayName(): String = "GitLab CI Manager"

    override fun createComponent(): JComponent {
        val addButton = JButton("Add Account...").apply {
            addActionListener {
                val dialog = GitLabAccountDialog(project)
                if (dialog.showAndGet()) {
                    reloadAccountsTable()
                    updateManualFieldsEnabled()
                    refreshDetectedStatus()
                }
            }
        }
        val editButton = JButton("Edit...").apply {
            addActionListener {
                val selected = selectedAccount() ?: return@addActionListener
                val dialog = GitLabAccountDialog(project, existingAccount = selected)
                if (dialog.showAndGet()) {
                    reloadAccountsTable()
                    updateManualFieldsEnabled()
                    refreshDetectedStatus()
                }
            }
        }
        val removeButton = JButton("Remove").apply {
            addActionListener {
                val selected = selectedAccount() ?: return@addActionListener
                accountManager.removeAccount(selected.id)
                reloadAccountsTable()
                updateManualFieldsEnabled()
                refreshDetectedStatus()
            }
        }

        val accountButtons = JPanel(FlowLayout(FlowLayout.LEFT, 6, 0)).apply {
            add(addButton)
            add(editButton)
            add(removeButton)
        }

        val accountsPanel = JPanel(BorderLayout(0, 6)).apply {
            add(JBScrollPane(accountsTable).apply { preferredSize = Dimension(480, 130) }, BorderLayout.CENTER)
            add(accountButtons, BorderLayout.SOUTH)
        }

        autoDetectCheckBox.addActionListener {
            if (!autoDetectCheckBox.isSelected) {
                manualOverrideCheckBox.isSelected = true
            }
            updateManualFieldsEnabled()
        }
        manualOverrideCheckBox.addActionListener {
            updateManualFieldsEnabled()
        }

        reset()

        val form = FormBuilder.createFormBuilder()
            .addComponent(JBLabel("<html><b>Global GitLab &amp; GitHub Accounts</b> (signed in once across all projects)</html>"), 1)
            .addComponent(accountsPanel, 4)
            .addSeparator(8)
            .addComponent(JBLabel("<html><b>Global Network &amp; Display</b></html>"), 4)
            .addLabeledComponent("HTTP Proxy Host (optional):", proxyHostField, 1, false)
            .addLabeledComponent("HTTP Proxy Port (optional):", proxyPortField, 1, false)
            .addLabeledComponent("Pipelines per page (1-100):", limitField, 1, false)
            .addSeparator(8)
            .addComponent(JBLabel("<html><b>Current Workspace Detection</b></html>"), 4)
            .addComponent(autoDetectCheckBox, 1)
            .addLabeledComponent("Detected status:", detectedStatusLabel, 1, false)
            .addComponent(manualOverrideCheckBox, 4)
            .addLabeledComponent("Manual Account:", manualAccountCombo, 1, false)
            .addLabeledComponent("Manual Project ID or Path:", manualProjectField, 1, false)
            .addComponentFillVertically(JPanel(), 0)
            .panel

        panel = JPanel(BorderLayout()).apply {
            add(form, BorderLayout.NORTH)
        }
        return panel!!
    }

    private fun selectedAccount(): GitLabAccount? {
        val row = accountsTable.selectedRow
        return if (row in accountsSnapshot.indices) accountsSnapshot[row] else null
    }

    private fun reloadAccountsTable() {
        val previousSelectedManualId = (manualAccountCombo.selectedItem as? AccountOption)?.account?.id
            ?: projectSettings.state.manualAccountId

        accountsSnapshot = accountManager.getAccounts()
        accountsModel.rowCount = 0
        manualAccountCombo.removeAllItems()

        accountsSnapshot.forEach { acc ->
            accountsModel.addRow(
                arrayOf(
                    acc.provider.displayName,
                    acc.username.ifBlank { "(unknown)" },
                    acc.normalizedUrl(),
                    if (acc.trustSelfSignedSsl) "Yes" else "No"
                )
            )
            manualAccountCombo.addItem(AccountOption(acc))
        }

        if (previousSelectedManualId.isNotBlank()) {
            for (i in 0 until manualAccountCombo.itemCount) {
                if (manualAccountCombo.getItemAt(i).account.id == previousSelectedManualId) {
                    manualAccountCombo.selectedIndex = i
                    break
                }
            }
        }
    }

    private fun updateManualFieldsEnabled() {
        val manualActive = manualOverrideCheckBox.isSelected || !autoDetectCheckBox.isSelected
        manualAccountCombo.isEnabled = manualActive && manualAccountCombo.itemCount > 0
        manualProjectField.isEnabled = manualActive
    }

    private fun refreshDetectedStatus() {
        val res = GitLabProjectResolver.resolveForProject(project, accountManager, projectSettings)
        detectedStatusLabel.text = when (res) {
            is ResolutionResult.Connected -> {
                val branch = res.active.repo?.currentBranch?.let { " (branch: $it)" } ?: ""
                val mode = if (res.active.isManualOverride) "Manual: " else "Auto-detected: "
                "$mode${res.active.projectIdOrPath} @ ${res.active.account.normalizedUrl()}$branch"
            }
            is ResolutionResult.NeedsLogin ->
                "Detected ${res.detectedProjectPath} on ${res.suggestedInstanceUrl} (not signed in)"
            is ResolutionResult.NoAccountConfigured ->
                res.detectedProjectPath?.let { "Detected $it (${res.suggestedInstanceUrl}), no accounts signed in" }
                    ?: "No GitLab accounts configured"
            is ResolutionResult.NoRemotesFound ->
                ".git found (${res.detectedRepos.size} repo), but no Git remotes configured"
            is ResolutionResult.NoGitRepoFound ->
                "No .git repository found in workspace"
            is ResolutionResult.ManualConfigIncomplete ->
                res.message
        }
    }

    override fun isModified(): Boolean {
        val gs = accountManager.state
        val ps = projectSettings.state
        val selectedManualAccountId = (manualAccountCombo.selectedItem as? AccountOption)?.account?.id ?: ""

        return proxyHostField.text.trim() != gs.proxyHost ||
            (proxyPortField.text.trim().toIntOrNull() ?: 0) != gs.proxyPort ||
            (limitField.text.trim().toIntOrNull() ?: 25) != gs.pipelinesLimit ||
            autoDetectCheckBox.isSelected != ps.autoDetectFromGit ||
            manualOverrideCheckBox.isSelected != ps.manualOverrideEnabled ||
            selectedManualAccountId != ps.manualAccountId ||
            manualProjectField.text.trim() != ps.manualProjectIdOrPath
    }

    override fun apply() {
        accountManager.updateGlobalNetworkSettings(
            proxyHost = proxyHostField.text,
            proxyPort = proxyPortField.text.trim().toIntOrNull() ?: 0,
            pipelinesLimit = limitField.text.trim().toIntOrNull() ?: 25
        )

        val ps = projectSettings.state
        ps.autoDetectFromGit = autoDetectCheckBox.isSelected
        ps.manualOverrideEnabled = manualOverrideCheckBox.isSelected
        ps.manualAccountId = (manualAccountCombo.selectedItem as? AccountOption)?.account?.id ?: ""
        ps.manualProjectIdOrPath = manualProjectField.text.trim()

        accountManager.notifyAccountsChanged()
        refreshDetectedStatus()
    }

    override fun reset() {
        accountManager.migrateLegacyProjectSettingsIfNeeded(project, projectSettings)
        reloadAccountsTable()

        val gs = accountManager.state
        val ps = projectSettings.state

        proxyHostField.text = gs.proxyHost
        proxyPortField.text = if (gs.proxyPort > 0) gs.proxyPort.toString() else ""
        limitField.text = gs.pipelinesLimit.toString()

        autoDetectCheckBox.isSelected = ps.autoDetectFromGit
        manualOverrideCheckBox.isSelected = ps.manualOverrideEnabled
        manualProjectField.text = ps.manualProjectIdOrPath

        updateManualFieldsEnabled()
        refreshDetectedStatus()
    }
}
