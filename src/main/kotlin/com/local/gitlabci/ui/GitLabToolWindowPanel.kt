package com.local.gitlabci.ui

import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.ui.JBSplitter
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.table.JBTable
import com.intellij.util.ui.JBUI
import com.local.gitlabci.api.GitLabApiClient
import com.local.gitlabci.api.GitLabConnectionConfig
import com.local.gitlabci.auth.GitLabAccountManager
import com.local.gitlabci.auth.GitLabAccountsListener
import com.local.gitlabci.git.GitLabProjectResolver
import com.local.gitlabci.git.RepoMatch
import com.local.gitlabci.git.ResolutionResult
import com.local.gitlabci.git.ResolvedTarget
import com.local.gitlabci.model.Job
import com.local.gitlabci.model.Pipeline
import com.local.gitlabci.settings.GitLabSettingsConfigurable
import com.local.gitlabci.settings.GitLabSettingsState
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.FlowLayout
import java.awt.Font
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import javax.swing.*
import javax.swing.table.DefaultTableModel

class GitLabToolWindowPanel(private val project: Project) : JPanel(BorderLayout()), Disposable {

    private val accountManager = GitLabAccountManager.getInstance()
    private val projectSettings = GitLabSettingsState.getInstance(project)
    private val api = GitLabApiClient()

    private var activeTarget: ResolvedTarget? = null
    private var repoCandidates: List<RepoMatch> = emptyList()
    private var isUpdatingSelectors = false

    private var pipelines: List<Pipeline> = emptyList()
    private var jobs: List<Job> = emptyList()

    private val pipelinesModel = object : DefaultTableModel(
        arrayOf("ID", "Status", "Ref", "SHA", "Duration", "User"), 0
    ) {
        override fun isCellEditable(row: Int, column: Int) = false
    }

    private val jobsModel = object : DefaultTableModel(
        arrayOf("ID", "Stage", "Job", "Status", "Duration"), 0
    ) {
        override fun isCellEditable(row: Int, column: Int) = false
    }

    private val pipelinesTable = JBTable(pipelinesModel).apply {
        selectionModel.selectionMode = ListSelectionModel.SINGLE_SELECTION
    }

    private val jobsTable = JBTable(jobsModel).apply {
        selectionModel.selectionMode = ListSelectionModel.SINGLE_SELECTION
    }

    private val logArea = JTextArea().apply {
        isEditable = false
        font = Font(Font.MONOSPACED, Font.PLAIN, 12)
        text = "Select a pipeline and job to inspect logs."
    }

    private val repoSelector = JComboBox<RepoOption>().apply {
        isVisible = false
        addActionListener {
            if (isUpdatingSelectors) return@addActionListener
            val selected = selectedItem as? RepoOption ?: return@addActionListener
            projectSettings.state.selectedRepoRoot = selected.match.repo.rootPath.toString()
            resolveAndRefresh(autoLoadPipelines = true)
        }
    }

    private val contextLabel = JBLabel("Detecting Git repository...").apply {
        border = JBUI.Borders.empty(0, 6)
    }

    private val cardLayout = CardLayout()
    private val centerCards = JPanel(cardLayout)

    private val emptyTitleLabel = JBLabel().apply {
        font = font.deriveFont(Font.BOLD, font.size2D + 2f)
    }
    private val emptySubtitleLabel = JBLabel()
    private val emptyPrimaryButton = JButton()
    private val emptySecondaryButton = JButton()

    private val pipelineActionButtons = mutableListOf<JButton>()

    private data class RepoOption(val match: RepoMatch) {
        override fun toString(): String {
            val branch = match.repo.currentBranch?.let { " [$it]" } ?: ""
            return "${match.repo.displayName}$branch"
        }
    }

    init {
        val toolbar = JPanel(FlowLayout(FlowLayout.LEFT, 6, 4)).apply {
            val refreshBtn = JButton("Refresh").apply { addActionListener { resolveAndRefresh(autoLoadPipelines = true) } }
            val runBtn = JButton("Run Pipeline").apply { addActionListener { runNewPipeline() } }
            val retryPipeBtn = JButton("Retry Pipeline").apply { addActionListener { retrySelectedPipeline() } }
            val cancelPipeBtn = JButton("Cancel Pipeline").apply { addActionListener { cancelSelectedPipeline() } }
            val playJobBtn = JButton("Play Job").apply { addActionListener { playSelectedJob() } }
            val retryJobBtn = JButton("Retry Job").apply { addActionListener { retrySelectedJob() } }
            val cancelJobBtn = JButton("Cancel Job").apply { addActionListener { cancelSelectedJob() } }
            val accountsBtn = JButton("Sign In / Accounts").apply {
                addActionListener { openAccountLogin() }
            }
            val settingsBtn = JButton("Settings").apply {
                addActionListener { openSettings() }
            }

            pipelineActionButtons.addAll(
                listOf(runBtn, retryPipeBtn, cancelPipeBtn, playJobBtn, retryJobBtn, cancelJobBtn)
            )

            add(refreshBtn)
            add(runBtn)
            add(retryPipeBtn)
            add(cancelPipeBtn)
            add(playJobBtn)
            add(retryJobBtn)
            add(cancelJobBtn)
            add(accountsBtn)
            add(settingsBtn)
        }

        val statusBar = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2)).apply {
            border = JBUI.Borders.customLineBottom(JBUI.CurrentTheme.ToolWindow.borderColor())
            add(repoSelector)
            add(contextLabel)
        }

        val topPanel = JPanel(BorderLayout()).apply {
            add(statusBar, BorderLayout.NORTH)
            add(toolbar, BorderLayout.SOUTH)
        }

        val leftSplit = JBSplitter(true, 0.55f).apply {
            firstComponent = JBScrollPane(pipelinesTable)
            secondComponent = JBScrollPane(jobsTable)
        }

        val mainSplit = JBSplitter(false, 0.5f).apply {
            firstComponent = leftSplit
            secondComponent = JBScrollPane(logArea)
        }

        val emptyPanel = buildEmptyStatePanel()

        centerCards.add(mainSplit, CARD_PIPELINES)
        centerCards.add(emptyPanel, CARD_EMPTY)

        add(topPanel, BorderLayout.NORTH)
        add(centerCards, BorderLayout.CENTER)

        pipelinesTable.selectionModel.addListSelectionListener { e ->
            if (!e.valueIsAdjusting) {
                selectedPipeline()?.let { loadJobs(it.id) }
            }
        }

        jobsTable.selectionModel.addListSelectionListener { e ->
            if (!e.valueIsAdjusting) {
                selectedJob()?.let { loadJobLog(it.id) }
            }
        }

        subscribeToAccountAndGitChanges()

        SwingUtilities.invokeLater {
            resolveAndRefresh(autoLoadPipelines = true)
        }
    }

    private fun buildEmptyStatePanel(): JPanel {
        val container = JPanel(GridBagLayout())
        val content = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            border = JBUI.Borders.empty(24)
        }

        emptyTitleLabel.alignmentX = CENTER_ALIGNMENT
        emptySubtitleLabel.alignmentX = CENTER_ALIGNMENT

        val buttonsRow = JPanel(FlowLayout(FlowLayout.CENTER, 8, 0)).apply {
            alignmentX = CENTER_ALIGNMENT
            add(emptyPrimaryButton)
            add(emptySecondaryButton)
        }

        content.add(emptyTitleLabel)
        content.add(Box.createVerticalStrut(8))
        content.add(emptySubtitleLabel)
        content.add(Box.createVerticalStrut(14))
        content.add(buttonsRow)

        container.add(content, GridBagConstraints())
        return container
    }

    private fun subscribeToAccountAndGitChanges() {
        ApplicationManager.getApplication().messageBus
            .connect(this)
            .subscribe(
                GitLabAccountManager.GITLAB_ACCOUNTS_CHANGED_TOPIC,
                GitLabAccountsListener {
                    SwingUtilities.invokeLater {
                        resolveAndRefresh(autoLoadPipelines = true)
                    }
                }
            )

        project.messageBus
            .connect(this)
            .subscribe(
                VirtualFileManager.VFS_CHANGES,
                object : BulkFileListener {
                    override fun after(events: List<VFileEvent>) {
                        val relevant = events.any { event ->
                            val p = event.path.replace('\\', '/')
                            p.endsWith("/.git/HEAD") || p.endsWith("/.git/config") || p.endsWith("/.git")
                        }
                        if (relevant) {
                            SwingUtilities.invokeLater {
                                resolveAndRefresh(autoLoadPipelines = false)
                            }
                        }
                    }
                }
            )
    }

    override fun dispose() {
        // MessageBus connections tied to `this` are disposed automatically.
    }

    private fun openAccountLogin(suggestedUrl: String? = null) {
        val dialog = GitLabAccountDialog(project, suggestedInstanceUrl = suggestedUrl)
        if (dialog.showAndGet()) {
            resolveAndRefresh(autoLoadPipelines = true)
        }
    }

    private fun openSettings() {
        ShowSettingsUtil.getInstance()
            .showSettingsDialog(project, GitLabSettingsConfigurable::class.java)
    }

    private fun setActionButtonsEnabled(enabled: Boolean) {
        pipelineActionButtons.forEach { it.isEnabled = enabled }
    }

    fun resolveAndRefresh(autoLoadPipelines: Boolean = true) {
        val result = GitLabProjectResolver.resolveForProject(project, accountManager, projectSettings)
        when (result) {
            is ResolutionResult.Connected -> {
                activeTarget = result.active
                repoCandidates = result.allRepoCandidates
                updateRepoSelector(result.allRepoCandidates, result.active)
                updateConnectedContextLabel(result.active)
                setActionButtonsEnabled(true)
                cardLayout.show(centerCards, CARD_PIPELINES)
                if (autoLoadPipelines) {
                    refreshPipelines()
                }
            }

            is ResolutionResult.NoAccountConfigured -> {
                activeTarget = null
                repoCandidates = emptyList()
                repoSelector.isVisible = false
                setActionButtonsEnabled(false)
                contextLabel.text = "Not signed in to GitLab"
                val suggestedUrl = result.suggestedInstanceUrl
                val detectedPath = result.detectedProjectPath
                val subtitle = if (suggestedUrl != null && detectedPath != null) {
                    "<html><center>Detected Git repository <b>$detectedPath</b> on <b>$suggestedUrl</b>.<br>" +
                        "Sign in once and every .git project on this GitLab host will load automatically.</center></html>"
                } else {
                    "<html><center>Sign in to GitLab once, then any project with .git files is recognized automatically.</center></html>"
                }
                showEmptyState(
                    title = "Sign in to GitLab",
                    subtitle = subtitle,
                    primaryLabel = if (suggestedUrl != null) "Sign in to $suggestedUrl..." else "Sign in to GitLab...",
                    primaryAction = { openAccountLogin(suggestedUrl) },
                    secondaryLabel = "Open Settings...",
                    secondaryAction = { openSettings() }
                )
            }

            is ResolutionResult.NeedsLogin -> {
                activeTarget = null
                repoCandidates = emptyList()
                repoSelector.isVisible = false
                setActionButtonsEnabled(false)
                contextLabel.text = "Detected ${result.detectedProjectPath} (${result.suggestedInstanceUrl}) — sign-in required"
                showEmptyState(
                    title = "GitLab Account Needed for ${result.remote.parsed.host}",
                    subtitle = "<html><center>Detected Git repository <b>${result.detectedProjectPath}</b> via remote <code>${result.remote.name}</code>.<br>" +
                        "Sign in to <b>${result.suggestedInstanceUrl}</b> once to view its pipelines.</center></html>",
                    primaryLabel = "Sign in to ${result.suggestedInstanceUrl}...",
                    primaryAction = { openAccountLogin(result.suggestedInstanceUrl) },
                    secondaryLabel = "Open Settings...",
                    secondaryAction = { openSettings() }
                )
            }

            is ResolutionResult.NoRemotesFound -> {
                activeTarget = null
                repoCandidates = emptyList()
                repoSelector.isVisible = false
                setActionButtonsEnabled(false)
                contextLabel.text = "Git repository found, no remotes configured"
                showEmptyState(
                    title = "No Git Remotes Found",
                    subtitle = "<html><center>A .git repository was found in this workspace, but no remote URLs are configured yet.<br>" +
                        "Add a GitLab remote or configure a manual project override in Settings.</center></html>",
                    primaryLabel = "Rescan .git",
                    primaryAction = { resolveAndRefresh(autoLoadPipelines = true) },
                    secondaryLabel = "Manual Override...",
                    secondaryAction = { openSettings() }
                )
            }

            is ResolutionResult.NoGitRepoFound -> {
                activeTarget = null
                repoCandidates = emptyList()
                repoSelector.isVisible = false
                setActionButtonsEnabled(false)
                contextLabel.text = "No .git repository detected"
                showEmptyState(
                    title = "No Git Repository Detected",
                    subtitle = "<html><center>This workspace does not contain any .git files.<br>" +
                        "Open a Git-backed project or configure a manual project override in Settings.</center></html>",
                    primaryLabel = "Rescan .git",
                    primaryAction = { resolveAndRefresh(autoLoadPipelines = true) },
                    secondaryLabel = "Manual Override...",
                    secondaryAction = { openSettings() }
                )
            }

            is ResolutionResult.ManualConfigIncomplete -> {
                activeTarget = null
                repoCandidates = emptyList()
                repoSelector.isVisible = false
                setActionButtonsEnabled(false)
                contextLabel.text = "Manual configuration incomplete"
                showEmptyState(
                    title = "Manual Configuration Incomplete",
                    subtitle = "<html><center>${result.message}</center></html>",
                    primaryLabel = "Open Settings...",
                    primaryAction = { openSettings() },
                    secondaryLabel = "Sign In...",
                    secondaryAction = { openAccountLogin() }
                )
            }
        }
    }

    private fun showEmptyState(
        title: String,
        subtitle: String,
        primaryLabel: String,
        primaryAction: () -> Unit,
        secondaryLabel: String,
        secondaryAction: () -> Unit
    ) {
        emptyTitleLabel.text = title
        emptySubtitleLabel.text = subtitle
        rebindButton(emptyPrimaryButton, primaryLabel, primaryAction)
        rebindButton(emptySecondaryButton, secondaryLabel, secondaryAction)
        cardLayout.show(centerCards, CARD_EMPTY)
    }

    private fun rebindButton(button: JButton, label: String, action: () -> Unit) {
        button.actionListeners.forEach { button.removeActionListener(it) }
        button.text = label
        button.addActionListener { action() }
    }

    private fun updateRepoSelector(candidates: List<RepoMatch>, active: ResolvedTarget) {
        isUpdatingSelectors = true
        try {
            repoSelector.removeAllItems()
            if (candidates.size > 1 && !active.isManualOverride) {
                candidates.forEach { repoSelector.addItem(RepoOption(it)) }
                val activeRoot = active.repo?.rootPath?.toString()
                for (i in 0 until repoSelector.itemCount) {
                    if (repoSelector.getItemAt(i).match.repo.rootPath.toString() == activeRoot) {
                        repoSelector.selectedIndex = i
                        break
                    }
                }
                repoSelector.isVisible = true
            } else {
                repoSelector.isVisible = false
            }
        } finally {
            isUpdatingSelectors = false
        }
    }

    private fun updateConnectedContextLabel(target: ResolvedTarget) {
        val branchPart = target.repo?.currentBranch?.let { " | branch: $it" } ?: ""
        val sourcePart = if (target.isManualOverride) " (manual)" else ""
        contextLabel.text = "${target.projectIdOrPath} — ${target.account.label()}$branchPart$sourcePart"
    }

    private fun requireTargetConfig(): Pair<GitLabConnectionConfig, String>? {
        val target = activeTarget
        if (target == null) {
            resolveAndRefresh(autoLoadPipelines = false)
            return null
        }
        return GitLabConnectionConfig.fromAccount(target.account, accountManager) to target.projectIdOrPath
    }

    private fun selectedPipeline(): Pipeline? {
        val row = pipelinesTable.selectedRow
        return if (row in pipelines.indices) pipelines[row] else null
    }

    private fun selectedJob(): Job? {
        val row = jobsTable.selectedRow
        return if (row in jobs.indices) jobs[row] else null
    }

    private fun runAsync(task: () -> Unit) {
        ApplicationManager.getApplication().executeOnPooledThread {
            try {
                task()
            } catch (ex: Exception) {
                notify(ex.message ?: ex.javaClass.simpleName, NotificationType.ERROR)
            }
        }
    }

    private fun notify(message: String, type: NotificationType = NotificationType.INFORMATION) {
        SwingUtilities.invokeLater {
            NotificationGroupManager.getInstance()
                .getNotificationGroup("GitLab CI Notifications")
                .createNotification("GitLab CI", message, type)
                .notify(project)
        }
    }

    private fun formatDuration(seconds: Double?): String {
        if (seconds == null) return "-"
        val total = seconds.toInt()
        val m = total / 60
        val s = total % 60
        return if (m > 0) "${m}m ${s}s" else "${s}s"
    }

    fun refreshPipelines() {
        val (config, projectPath) = requireTargetConfig() ?: return
        val limit = accountManager.state.pipelinesLimit
        runAsync {
            val list = api.listPipelines(config, projectPath, limit)
            SwingUtilities.invokeLater {
                pipelines = list
                pipelinesModel.rowCount = 0
                jobs = emptyList()
                jobsModel.rowCount = 0
                logArea.text = if (list.isEmpty()) {
                    "No pipelines found for $projectPath."
                } else {
                    "Select a pipeline and job to inspect logs."
                }
                list.forEach { p ->
                    pipelinesModel.addRow(
                        arrayOf<Any>(
                            p.id,
                            p.status,
                            p.ref,
                            p.sha.take(8),
                            formatDuration(p.duration),
                            p.user?.username ?: "-"
                        )
                    )
                }
                if (list.isNotEmpty()) {
                    pipelinesTable.setRowSelectionInterval(0, 0)
                }
            }
        }
    }

    private fun loadJobs(pipelineId: Long) {
        val (config, projectPath) = requireTargetConfig() ?: return
        runAsync {
            val list = api.listPipelineJobs(config, projectPath, pipelineId)
            SwingUtilities.invokeLater {
                jobs = list
                jobsModel.rowCount = 0
                list.forEach { j ->
                    jobsModel.addRow(
                        arrayOf<Any>(j.id, j.stage, j.name, j.status, formatDuration(j.duration))
                    )
                }
            }
        }
    }

    private fun loadJobLog(jobId: Long) {
        val (config, projectPath) = requireTargetConfig() ?: return
        runAsync {
            SwingUtilities.invokeLater { logArea.text = "Loading log for job #$jobId..." }
            val trace = api.getJobTrace(config, projectPath, jobId)
            SwingUtilities.invokeLater {
                logArea.text = if (trace.isBlank()) "(empty log)" else trace
                logArea.caretPosition = logArea.document.length
            }
        }
    }

    private fun runNewPipeline() {
        val (config, projectPath) = requireTargetConfig() ?: return
        val defaultRef = activeTarget?.repo?.currentBranch
            ?: selectedPipeline()?.ref
            ?: "main"
        val dialog = RunPipelineDialog(project, defaultRef)
        if (!dialog.showAndGet()) return
        val ref = dialog.getRef()
        if (ref.isBlank()) {
            notify("Branch or tag ref cannot be empty.", NotificationType.WARNING)
            return
        }
        val vars = dialog.getVariables()
        runAsync {
            val created = api.createPipeline(config, projectPath, ref, vars)
            notify("Created pipeline #${created.id} on $ref (${created.status}).")
            refreshPipelines()
        }
    }

    private fun retrySelectedPipeline() {
        val p = selectedPipeline() ?: return
        val (config, projectPath) = requireTargetConfig() ?: return
        runAsync {
            val res = api.retryPipeline(config, projectPath, p.id)
            notify("Retried pipeline #${res.id} (${res.status}).")
            refreshPipelines()
        }
    }

    private fun cancelSelectedPipeline() {
        val p = selectedPipeline() ?: return
        val (config, projectPath) = requireTargetConfig() ?: return
        runAsync {
            val res = api.cancelPipeline(config, projectPath, p.id)
            notify("Canceled pipeline #${res.id} (${res.status}).")
            refreshPipelines()
        }
    }

    private fun playSelectedJob() {
        val j = selectedJob() ?: return
        val (config, projectPath) = requireTargetConfig() ?: return
        runAsync {
            val res = api.playJob(config, projectPath, j.id)
            notify("Triggered manual job '${res.name}' (#${res.id}).")
            selectedPipeline()?.let { loadJobs(it.id) }
        }
    }

    private fun retrySelectedJob() {
        val j = selectedJob() ?: return
        val (config, projectPath) = requireTargetConfig() ?: return
        runAsync {
            val res = api.retryJob(config, projectPath, j.id)
            notify("Retried job '${res.name}' (#${res.id}).")
            selectedPipeline()?.let { loadJobs(it.id) }
        }
    }

    private fun cancelSelectedJob() {
        val j = selectedJob() ?: return
        val (config, projectPath) = requireTargetConfig() ?: return
        runAsync {
            val res = api.cancelJob(config, projectPath, j.id)
            notify("Canceled job '${res.name}' (#${res.id}).")
            selectedPipeline()?.let { loadJobs(it.id) }
        }
    }

    companion object {
        private const val CARD_PIPELINES = "pipelines"
        private const val CARD_EMPTY = "empty"
    }
}
