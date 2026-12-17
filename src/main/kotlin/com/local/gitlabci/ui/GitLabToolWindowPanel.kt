package com.local.gitlabci.ui

import com.intellij.icons.AllIcons
import com.intellij.ide.BrowserUtil
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.ui.ColoredTreeCellRenderer
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.treeStructure.Tree
import com.intellij.util.ui.JBUI
import com.local.gitlabci.api.CiProviderClient
import com.local.gitlabci.api.GitLabConnectionConfig
import com.local.gitlabci.auth.GitLabAccountManager
import com.local.gitlabci.auth.GitLabAccountsListener
import com.local.gitlabci.git.GitLabProjectResolver
import com.local.gitlabci.git.RepoMatch
import com.local.gitlabci.git.ResolutionResult
import com.local.gitlabci.git.ResolvedTarget
import com.local.gitlabci.model.CiWorkflow
import com.local.gitlabci.model.GitProviderType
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
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.util.concurrent.ConcurrentHashMap
import javax.swing.*
import javax.swing.event.TreeExpansionEvent
import javax.swing.event.TreeWillExpandListener
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel
import javax.swing.tree.TreePath
import javax.swing.tree.TreeSelectionModel

fun interface GitLabPipelineStatusListener {
    fun onCurrentBranchPipelineUpdated(target: ResolvedTarget?, pipeline: Pipeline?)
}

class GitLabToolWindowPanel(private val project: Project) : JPanel(BorderLayout()), Disposable {

    private val accountManager = GitLabAccountManager.getInstance()
    private val projectSettings = GitLabSettingsState.getInstance(project)
    private val api = CiProviderClient()

    private var activeTarget: ResolvedTarget? = null
    private var isUpdatingSelectors = false

    private var currentBranchPipeline: Pipeline? = null
    private var recentPipelines: List<Pipeline> = emptyList()
    private val jobsByPipelineId = ConcurrentHashMap<Long, List<Job>>()
    private val loadingPipelineIds = ConcurrentHashMap.newKeySet<Long>()

    private sealed interface TreeNodeData
    private data class SectionNodeData(val title: String, val isCurrentBranch: Boolean) : TreeNodeData
    private data class PipelineNodeData(val pipeline: Pipeline, val isCurrentBranchLatest: Boolean = false) : TreeNodeData
    private data class StageNodeData(val pipeline: Pipeline, val stageGroup: StageGroup) : TreeNodeData
    private data class JobNodeData(val pipeline: Pipeline, val job: Job) : TreeNodeData
    private data class PlaceholderNodeData(val text: String, val isError: Boolean = false) : TreeNodeData

    private val rootNode = DefaultMutableTreeNode("GitLab CI")
    private val treeModel = DefaultTreeModel(rootNode)
    private val tree = Tree(treeModel).apply {
        isRootVisible = false
        showsRootHandles = true
        selectionModel.selectionMode = TreeSelectionModel.SINGLE_TREE_SELECTION
        cellRenderer = GitLabTreeCellRenderer()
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
        border = JBUI.Borders.empty(2, 6)
    }

    private val cardLayout = CardLayout()
    private val centerCards = JPanel(cardLayout)

    private val emptyTitleLabel = JBLabel().apply {
        font = font.deriveFont(Font.BOLD, font.size2D + 2f)
    }
    private val emptySubtitleLabel = JBLabel()
    private val emptyPrimaryButton = JButton()
    private val emptySecondaryButton = JButton()

    private val refreshBtn = createToolbarIconButton("Refresh pipelines", AllIcons.Actions.Refresh) {
        resolveAndRefresh(autoLoadPipelines = true)
    }
    private val runPipelineBtn = createToolbarIconButton("Run new pipeline", AllIcons.Actions.Execute) {
        runNewPipeline()
    }
    private val accountsBtn = createToolbarIconButton("GitLab accounts", AllIcons.General.User) {
        openAccountLogin()
    }
    private val settingsBtn = createToolbarIconButton("Settings", AllIcons.General.Settings) {
        openSettings()
    }

    // Bottom selection action bar (acts on selected Job or Pipeline)
    private val viewLogBtn = JButton("View Log", AllIcons.FileTypes.Text).apply {
        addActionListener { openSelectedJobLog() }
    }
    private val restartBtn = JButton("Restart", AllIcons.Actions.Restart).apply {
        addActionListener { restartSelected() }
    }
    private val abortBtn = JButton("Abort", AllIcons.Actions.Cancel).apply {
        addActionListener { abortSelected() }
    }
    private val playBtn = JButton("Play", AllIcons.Actions.Execute).apply {
        addActionListener { playSelectedJob() }
    }
    private val openWebBtn = JButton("", AllIcons.Ide.External_link_arrow).apply {
        toolTipText = "Open selected item in GitLab"
        addActionListener { openSelectedInBrowser() }
    }
    private val selectionActionBar = JPanel(FlowLayout(FlowLayout.LEFT, 4, 4)).apply {
        border = JBUI.Borders.customLineTop(JBUI.CurrentTheme.ToolWindow.borderColor())
        add(viewLogBtn)
        add(playBtn)
        add(restartBtn)
        add(abortBtn)
        add(openWebBtn)
    }

    private data class RepoOption(val match: RepoMatch) {
        override fun toString(): String {
            val branch = match.repo.currentBranch?.let { " [$it]" } ?: ""
            return "${match.repo.displayName}$branch"
        }
    }

    private inner class GitLabTreeCellRenderer : ColoredTreeCellRenderer() {
        override fun customizeCellRenderer(
            tree: JTree,
            value: Any?,
            selected: Boolean,
            expanded: Boolean,
            leaf: Boolean,
            row: Int,
            hasFocus: Boolean
        ) {
            val node = value as? DefaultMutableTreeNode ?: return
            when (val data = node.userObject) {
                is SectionNodeData -> {
                    icon = if (data.isCurrentBranch) AllIcons.Vcs.Branch else AllIcons.Vcs.History
                    append(data.title, SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES)
                }

                is PipelineNodeData -> {
                    val p = data.pipeline
                    icon = GitLabStatusPresentation.iconForStatus(p.status)
                    append(p.displayTitle(), SimpleTextAttributes.REGULAR_ATTRIBUTES)
                    val parts = buildList {
                        if (p.ref.isNotBlank()) add(p.ref)
                        add(GitLabStatusPresentation.displayStatus(p.status))
                        GitLabStatusPresentation.formatDuration(p.duration).takeIf { it.isNotBlank() }?.let { add(it) }
                        GitLabStatusPresentation.formatRelativeTime(p.createdAt).takeIf { it.isNotBlank() }?.let { add(it) }
                    }
                    append("  ${parts.joinToString(" • ")}", SimpleTextAttributes.GRAYED_ATTRIBUTES)
                }

                is StageNodeData -> {
                    icon = GitLabStatusPresentation.iconForStatus(data.stageGroup.status)
                    append(data.stageGroup.stageName, SimpleTextAttributes.REGULAR_ATTRIBUTES)
                    val count = data.stageGroup.jobs.size
                    append(
                        "  ($count job${if (count == 1) "" else "s"})",
                        SimpleTextAttributes.GRAYED_ATTRIBUTES
                    )
                }

                is JobNodeData -> {
                    val j = data.job
                    icon = GitLabStatusPresentation.iconForStatus(j.status)
                    append(j.name, SimpleTextAttributes.REGULAR_ATTRIBUTES)
                    val statusText = GitLabStatusPresentation.displayStatus(j.status)
                    val dur = GitLabStatusPresentation.formatDuration(j.duration)
                    val details = buildString {
                        append("  $statusText")
                        if (dur.isNotBlank()) append(" • $dur")
                        if (j.allowFailure && j.status.equals("failed", ignoreCase = true)) {
                            append(" (allowed to fail)")
                        }
                    }
                    append(details, SimpleTextAttributes.GRAYED_ATTRIBUTES)
                }

                is PlaceholderNodeData -> {
                    icon = if (data.isError) AllIcons.General.Warning else AllIcons.Process.Step_1
                    append(data.text, SimpleTextAttributes.GRAYED_ITALIC_ATTRIBUTES)
                }
            }
        }
    }

    init {
        val toolbarLeft = JPanel(FlowLayout(FlowLayout.LEFT, 4, 2)).apply {
            add(refreshBtn)
            add(runPipelineBtn)
        }
        val toolbarRight = JPanel(FlowLayout(FlowLayout.RIGHT, 4, 2)).apply {
            add(accountsBtn)
            add(settingsBtn)
        }
        val toolbarRow = JPanel(BorderLayout()).apply {
            add(toolbarLeft, BorderLayout.WEST)
            add(toolbarRight, BorderLayout.EAST)
        }

        val statusBar = JPanel(FlowLayout(FlowLayout.LEFT, 4, 2)).apply {
            border = JBUI.Borders.customLineBottom(JBUI.CurrentTheme.ToolWindow.borderColor())
            add(repoSelector)
            add(contextLabel)
        }

        val topPanel = JPanel(BorderLayout()).apply {
            add(toolbarRow, BorderLayout.NORTH)
            add(statusBar, BorderLayout.SOUTH)
        }

        val treePanel = JPanel(BorderLayout()).apply {
            add(JBScrollPane(tree), BorderLayout.CENTER)
            add(selectionActionBar, BorderLayout.SOUTH)
        }

        val emptyPanel = buildEmptyStatePanel()

        centerCards.add(treePanel, CARD_TREE)
        centerCards.add(emptyPanel, CARD_EMPTY)

        add(topPanel, BorderLayout.NORTH)
        add(centerCards, BorderLayout.CENTER)

        wireTreeInteractions()
        subscribeToUpdates()
        updateSelectionActionBar()

        SwingUtilities.invokeLater {
            resolveAndRefresh(autoLoadPipelines = true)
        }
    }

    private fun createToolbarIconButton(tooltip: String, icon: Icon, action: () -> Unit): JButton {
        return JButton(icon).apply {
            toolTipText = tooltip
            isFocusPainted = false
            margin = JBUI.insets(2, 6)
            addActionListener { action() }
        }
    }

    private fun wireTreeInteractions() {
        tree.addTreeSelectionListener {
            updateSelectionActionBar()
        }

        tree.addTreeWillExpandListener(object : TreeWillExpandListener {
            override fun treeWillExpand(event: TreeExpansionEvent) {
                val node = event.path.lastPathComponent as? DefaultMutableTreeNode ?: return
                val data = node.userObject as? PipelineNodeData ?: return
                ensurePipelineJobsLoaded(data.pipeline, expandStagesWhenDone = false)
            }

            override fun treeWillCollapse(event: TreeExpansionEvent) {}
        })

        tree.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                if (SwingUtilities.isLeftMouseButton(e) && e.clickCount == 2) {
                    val path = tree.getPathForLocation(e.x, e.y) ?: return
                    val node = path.lastPathComponent as? DefaultMutableTreeNode ?: return
                    if (node.userObject is JobNodeData) {
                        openSelectedJobLog()
                    }
                }
            }

            override fun mousePressed(e: MouseEvent) = maybeShowPopup(e)
            override fun mouseReleased(e: MouseEvent) = maybeShowPopup(e)

            private fun maybeShowPopup(e: MouseEvent) {
                if (!e.isPopupTrigger) return
                val path = tree.getPathForLocation(e.x, e.y) ?: return
                tree.selectionPath = path
                val node = path.lastPathComponent as? DefaultMutableTreeNode ?: return
                showContextMenu(node.userObject, e.x, e.y)
            }
        })

        tree.addKeyListener(object : KeyAdapter() {
            override fun keyPressed(e: KeyEvent) {
                if (e.keyCode == KeyEvent.VK_ENTER) {
                    val data = selectedNodeData()
                    if (data is JobNodeData) {
                        openSelectedJobLog()
                    }
                }
            }
        })
    }

    private fun showContextMenu(data: Any?, x: Int, y: Int) {
        val provider = activeTarget?.account?.provider ?: GitProviderType.GITLAB
        val providerLabel = provider.displayName
        val menu = JPopupMenu()
        when (data) {
            is JobNodeData -> {
                val j = data.job
                menu.add(JMenuItem("View Log", AllIcons.FileTypes.Text).apply {
                    addActionListener { openJobLog(data.pipeline.id, j) }
                })
                if (provider == GitProviderType.GITLAB && GitLabStatusPresentation.canPlay(j.status)) {
                    menu.add(JMenuItem("Play Manual Job", AllIcons.Actions.Execute).apply {
                        addActionListener { runJobAction(data.pipeline.id, j, "Started manual job") { cfg, path -> api.playJob(cfg, path, j.id) } }
                    })
                }
                if (GitLabStatusPresentation.canRetry(j.status)) {
                    menu.add(JMenuItem("Restart Job", AllIcons.Actions.Restart).apply {
                        addActionListener { runJobAction(data.pipeline.id, j, "Restarted") { cfg, path -> api.retryJob(cfg, path, j.id) } }
                    })
                }
                if (GitLabStatusPresentation.canCancel(j.status)) {
                    val abortText = if (provider == GitProviderType.GITHUB) "Abort Workflow Run" else "Abort Job"
                    menu.add(JMenuItem(abortText, AllIcons.Actions.Cancel).apply {
                        addActionListener {
                            runJobAction(data.pipeline.id, j, "Aborted") { cfg, path ->
                                api.cancelJob(cfg, path, j.id, j.runId ?: data.pipeline.id)
                            }
                        }
                    })
                }
                if (!j.webUrl.isNullOrBlank()) {
                    menu.addSeparator()
                    menu.add(JMenuItem("Open in $providerLabel", AllIcons.Ide.External_link_arrow).apply {
                        addActionListener { BrowserUtil.browse(j.webUrl) }
                    })
                }
            }

            is PipelineNodeData -> {
                val p = data.pipeline
                menu.add(JMenuItem("Refresh Jobs", AllIcons.Actions.Refresh).apply {
                    addActionListener { reloadPipelineJobs(p.id) }
                })
                if (GitLabStatusPresentation.canRetry(p.status)) {
                    menu.add(JMenuItem("Restart / Rerun", AllIcons.Actions.Restart).apply {
                        addActionListener { retryPipeline(p) }
                    })
                }
                if (GitLabStatusPresentation.canCancel(p.status)) {
                    menu.add(JMenuItem("Abort", AllIcons.Actions.Cancel).apply {
                        addActionListener { cancelPipeline(p) }
                    })
                }
                if (!p.webUrl.isNullOrBlank()) {
                    menu.addSeparator()
                    menu.add(JMenuItem("Open in $providerLabel", AllIcons.Ide.External_link_arrow).apply {
                        addActionListener { BrowserUtil.browse(p.webUrl) }
                    })
                }
            }

            else -> return
        }
        menu.show(tree, x, y)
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

    private fun subscribeToUpdates() {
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
                                resolveAndRefresh(autoLoadPipelines = true)
                            }
                        }
                    }
                }
            )

        project.messageBus
            .connect(this)
            .subscribe(
                GitLabJobLogFileEditor.GITLAB_JOB_CHANGED_TOPIC,
                GitLabJobChangedListener {
                    SwingUtilities.invokeLater {
                        refreshPipelines()
                    }
                }
            )
    }

    override fun dispose() {
        // MessageBus connections tied to `this` are disposed automatically.
    }

    private fun openAccountLogin(
        suggestedUrl: String? = null,
        suggestedProvider: GitProviderType? = null
    ) {
        val dialog = GitLabAccountDialog(
            project,
            suggestedInstanceUrl = suggestedUrl,
            suggestedProvider = suggestedProvider
        )
        if (dialog.showAndGet()) {
            resolveAndRefresh(autoLoadPipelines = true)
        }
    }

    private fun openSettings() {
        ShowSettingsUtil.getInstance()
            .showSettingsDialog(project, GitLabSettingsConfigurable::class.java)
    }

    fun resolveAndRefresh(autoLoadPipelines: Boolean = true) {
        val result = GitLabProjectResolver.resolveForProject(project, accountManager, projectSettings)
        when (result) {
            is ResolutionResult.Connected -> {
                activeTarget = result.active
                updateRepoSelector(result.allRepoCandidates, result.active)
                updateConnectedContextLabel(result.active)
                runPipelineBtn.isEnabled = true
                cardLayout.show(centerCards, CARD_TREE)
                if (autoLoadPipelines) {
                    refreshPipelines()
                }
            }

            is ResolutionResult.NoAccountConfigured -> {
                val providerLabel = result.suggestedProvider.displayName
                handleDisconnectedState(
                    statusText = "Not signed in",
                    title = "Sign in to $providerLabel",
                    subtitle = if (result.suggestedInstanceUrl != null && result.detectedProjectPath != null) {
                        "<html><center>Detected Git repository <b>${result.detectedProjectPath}</b> on <b>${result.suggestedInstanceUrl}</b>.<br>" +
                            "Sign in once and every .git project on this host will load automatically.</center></html>"
                    } else {
                        "<html><center>Sign in to GitLab or GitHub once, then any project with .git files is recognized automatically.</center></html>"
                    },
                    primaryLabel = result.suggestedInstanceUrl?.let { "Sign in to $it..." } ?: "Sign in...",
                    primaryAction = { openAccountLogin(result.suggestedInstanceUrl, result.suggestedProvider) },
                    secondaryLabel = "Open Settings...",
                    secondaryAction = { openSettings() }
                )
            }

            is ResolutionResult.NeedsLogin -> {
                val providerLabel = result.suggestedProvider.displayName
                handleDisconnectedState(
                    statusText = "Detected ${result.detectedProjectPath} (${result.suggestedInstanceUrl}) — sign-in required",
                    title = "$providerLabel Account Needed for ${result.remote.parsed.host}",
                    subtitle = "<html><center>Detected Git repository <b>${result.detectedProjectPath}</b> via remote <code>${result.remote.name}</code>.<br>" +
                        "Sign in to <b>${result.suggestedInstanceUrl}</b> once to view its pipelines/workflows.</center></html>",
                    primaryLabel = "Sign in to ${result.suggestedInstanceUrl}...",
                    primaryAction = { openAccountLogin(result.suggestedInstanceUrl, result.suggestedProvider) },
                    secondaryLabel = "Open Settings...",
                    secondaryAction = { openSettings() }
                )
            }

            is ResolutionResult.NoRemotesFound -> {
                handleDisconnectedState(
                    statusText = "Git repository found, no remotes configured",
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
                handleDisconnectedState(
                    statusText = "No .git repository detected",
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
                handleDisconnectedState(
                    statusText = "Manual configuration incomplete",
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

    private fun handleDisconnectedState(
        statusText: String,
        title: String,
        subtitle: String,
        primaryLabel: String,
        primaryAction: () -> Unit,
        secondaryLabel: String,
        secondaryAction: () -> Unit
    ) {
        activeTarget = null
        currentBranchPipeline = null
        recentPipelines = emptyList()
        jobsByPipelineId.clear()
        repoSelector.isVisible = false
        runPipelineBtn.isEnabled = false
        contextLabel.text = statusText
        updateSelectionActionBar()
        publishPipelineStatus(null, null)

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
        val branchPart = target.repo?.currentBranch?.let { " • $it" } ?: ""
        val manualPart = if (target.isManualOverride) " (manual)" else ""
        contextLabel.text = "${target.projectIdOrPath}$branchPart (${target.account.label()})$manualPart"
    }

    private fun requireTargetConfig(): Triple<ResolvedTarget, GitLabConnectionConfig, String>? {
        val target = activeTarget ?: run {
            resolveAndRefresh(autoLoadPipelines = false)
            return null
        }
        return Triple(target, GitLabConnectionConfig.fromAccount(target.account, accountManager), target.projectIdOrPath)
    }

    fun refreshPipelines() {
        val (target, config, projectPath) = requireTargetConfig() ?: return
        val limit = accountManager.state.pipelinesLimit
        val currentBranch = target.repo?.currentBranch

        runAsync {
            val recent = api.listPipelines(config, projectPath, limit)
            val branchLatest = if (!currentBranch.isNullOrBlank()) {
                recent.firstOrNull { it.ref == currentBranch }
                    ?: api.listPipelines(config, projectPath, limit = 1, ref = currentBranch).firstOrNull()
            } else {
                recent.firstOrNull()
            }

            val branchJobs = if (branchLatest != null) {
                runCatching { api.listPipelineJobs(config, projectPath, branchLatest.id) }.getOrNull()
            } else {
                null
            }

            SwingUtilities.invokeLater {
                if (activeTarget != target) return@invokeLater
                recentPipelines = recent
                currentBranchPipeline = branchLatest
                jobsByPipelineId.clear()
                loadingPipelineIds.clear()
                if (branchLatest != null && branchJobs != null) {
                    jobsByPipelineId[branchLatest.id] = branchJobs
                }
                rebuildTree(currentBranch)
                publishPipelineStatus(target, branchLatest)
            }
        }
    }

    private fun publishPipelineStatus(target: ResolvedTarget?, pipeline: Pipeline?) {
        project.messageBus
            .syncPublisher(GITLAB_PIPELINE_STATUS_TOPIC)
            .onCurrentBranchPipelineUpdated(target, pipeline)
    }

    private fun rebuildTree(currentBranch: String?) {
        rootNode.removeAllChildren()

        val branchTitle = if (!currentBranch.isNullOrBlank()) {
            "For current branch ($currentBranch)"
        } else {
            "Latest pipeline"
        }
        val currentBranchSection = DefaultMutableTreeNode(SectionNodeData(branchTitle, isCurrentBranch = true))
        val branchPipe = currentBranchPipeline
        if (branchPipe != null) {
            currentBranchSection.add(buildPipelineNode(branchPipe, isCurrentBranchLatest = true))
        } else {
            currentBranchSection.add(
                DefaultMutableTreeNode(
                    PlaceholderNodeData(
                        if (!currentBranch.isNullOrBlank()) "No pipeline found for branch '$currentBranch'" else "No pipelines found",
                        isError = true
                    )
                )
            )
        }
        rootNode.add(currentBranchSection)

        val recentSection = DefaultMutableTreeNode(SectionNodeData("Recent pipelines", isCurrentBranch = false))
        if (recentPipelines.isEmpty()) {
            recentSection.add(DefaultMutableTreeNode(PlaceholderNodeData("No recent pipelines", isError = true)))
        } else {
            recentPipelines.forEach { p ->
                recentSection.add(buildPipelineNode(p, isCurrentBranchLatest = false))
            }
        }
        rootNode.add(recentSection)

        treeModel.reload()

        // Expand "For current branch" -> Pipeline -> Stages (just like VS Code's sidebar)
        tree.expandPath(TreePath(currentBranchSection.path))
        if (currentBranchSection.childCount > 0) {
            val pipeNode = currentBranchSection.getChildAt(0) as DefaultMutableTreeNode
            if (pipeNode.userObject is PipelineNodeData) {
                tree.expandPath(TreePath(pipeNode.path))
                val totalJobs = jobsByPipelineId[branchPipe?.id]?.size ?: 0
                if (totalJobs in 1..30) {
                    for (i in 0 until pipeNode.childCount) {
                        val stageNode = pipeNode.getChildAt(i) as DefaultMutableTreeNode
                        tree.expandPath(TreePath(stageNode.path))
                    }
                }
            }
        }
        tree.expandPath(TreePath(recentSection.path))
        updateSelectionActionBar()
    }

    private fun buildPipelineNode(pipeline: Pipeline, isCurrentBranchLatest: Boolean): DefaultMutableTreeNode {
        val node = DefaultMutableTreeNode(PipelineNodeData(pipeline, isCurrentBranchLatest))
        populatePipelineChildren(node, pipeline)
        return node
    }

    private fun populatePipelineChildren(pipelineNode: DefaultMutableTreeNode, pipeline: Pipeline) {
        pipelineNode.removeAllChildren()
        val cachedJobs = jobsByPipelineId[pipeline.id]
        if (cachedJobs == null) {
            pipelineNode.add(DefaultMutableTreeNode(PlaceholderNodeData("Loading jobs...")))
            return
        }
        if (cachedJobs.isEmpty()) {
            pipelineNode.add(DefaultMutableTreeNode(PlaceholderNodeData("No jobs in this pipeline", isError = true)))
            return
        }
        val stages = GitLabStatusPresentation.groupJobsByStage(cachedJobs)
        for (stageGroup in stages) {
            val stageNode = DefaultMutableTreeNode(StageNodeData(pipeline, stageGroup))
            for (job in stageGroup.jobs) {
                stageNode.add(DefaultMutableTreeNode(JobNodeData(pipeline, job)))
            }
            pipelineNode.add(stageNode)
        }
    }

    private fun ensurePipelineJobsLoaded(pipeline: Pipeline, expandStagesWhenDone: Boolean) {
        if (jobsByPipelineId.containsKey(pipeline.id)) return
        reloadPipelineJobs(pipeline.id, expandStagesWhenDone)
    }

    private fun reloadPipelineJobs(pipelineId: Long, expandStagesWhenDone: Boolean = false) {
        if (!loadingPipelineIds.add(pipelineId)) return
        val (_, config, projectPath) = requireTargetConfig() ?: run {
            loadingPipelineIds.remove(pipelineId)
            return
        }

        runAsync {
            try {
                val jobs = api.listPipelineJobs(config, projectPath, pipelineId)
                jobsByPipelineId[pipelineId] = jobs
                SwingUtilities.invokeLater {
                    updateNodesForPipeline(pipelineId, expandStagesWhenDone)
                }
            } finally {
                loadingPipelineIds.remove(pipelineId)
            }
        }
    }

    private fun updateNodesForPipeline(pipelineId: Long, expandStages: Boolean) {
        val matchingNodes = mutableListOf<DefaultMutableTreeNode>()
        val e = rootNode.breadthFirstEnumeration()
        while (e.hasMoreElements()) {
            val node = e.nextElement() as DefaultMutableTreeNode
            val data = node.userObject as? PipelineNodeData
            if (data != null && data.pipeline.id == pipelineId) {
                matchingNodes.add(node)
            }
        }
        for (node in matchingNodes) {
            val wasExpanded = tree.isExpanded(TreePath(node.path))
            val pipe = (node.userObject as PipelineNodeData).pipeline
            populatePipelineChildren(node, pipe)
            treeModel.nodeStructureChanged(node)
            if (wasExpanded || expandStages) {
                tree.expandPath(TreePath(node.path))
                for (i in 0 until node.childCount) {
                    val stageNode = node.getChildAt(i) as DefaultMutableTreeNode
                    tree.expandPath(TreePath(stageNode.path))
                }
            }
        }
    }

    private fun selectedNodeData(): Any? {
        val node = tree.lastSelectedPathComponent as? DefaultMutableTreeNode ?: return null
        return node.userObject
    }

    private fun updateSelectionActionBar() {
        val provider = activeTarget?.account?.provider ?: GitProviderType.GITLAB
        when (val data = selectedNodeData()) {
            is JobNodeData -> {
                val j = data.job
                viewLogBtn.isEnabled = true
                playBtn.isVisible = provider == GitProviderType.GITLAB && GitLabStatusPresentation.canPlay(j.status)
                restartBtn.isEnabled = GitLabStatusPresentation.canRetry(j.status)
                restartBtn.toolTipText = "Restart / retry job '${j.name}'"
                abortBtn.isEnabled = GitLabStatusPresentation.canCancel(j.status)
                abortBtn.toolTipText = if (provider == GitProviderType.GITHUB) {
                    "Abort workflow run for '${j.name}'"
                } else {
                    "Abort job '${j.name}'"
                }
                openWebBtn.isEnabled = !j.webUrl.isNullOrBlank()
            }

            is PipelineNodeData -> {
                val p = data.pipeline
                viewLogBtn.isEnabled = false
                playBtn.isVisible = false
                restartBtn.isEnabled = GitLabStatusPresentation.canRetry(p.status)
                restartBtn.toolTipText = "Restart / rerun ${p.displayTitle()}"
                abortBtn.isEnabled = GitLabStatusPresentation.canCancel(p.status)
                abortBtn.toolTipText = "Abort ${p.displayTitle()}"
                openWebBtn.isEnabled = !p.webUrl.isNullOrBlank()
            }

            else -> {
                viewLogBtn.isEnabled = false
                playBtn.isVisible = false
                restartBtn.isEnabled = false
                abortBtn.isEnabled = false
                openWebBtn.isEnabled = false
            }
        }
    }

    private fun openSelectedJobLog() {
        val data = selectedNodeData() as? JobNodeData ?: return
        openJobLog(data.pipeline.id, data.job)
    }

    private fun openJobLog(pipelineId: Long, job: Job) {
        val (_, config, projectPath) = requireTargetConfig() ?: return
        GitLabJobLogFileEditor.openJobLog(project, config, projectPath, pipelineId, job)
    }

    private fun restartSelected() {
        when (val data = selectedNodeData()) {
            is JobNodeData -> runJobAction(data.pipeline.id, data.job, "Restarted") { cfg, path ->
                api.retryJob(cfg, path, data.job.id)
            }
            is PipelineNodeData -> retryPipeline(data.pipeline)
        }
    }

    private fun abortSelected() {
        when (val data = selectedNodeData()) {
            is JobNodeData -> runJobAction(data.pipeline.id, data.job, "Aborted") { cfg, path ->
                api.cancelJob(cfg, path, data.job.id, data.job.runId ?: data.pipeline.id)
            }
            is PipelineNodeData -> cancelPipeline(data.pipeline)
        }
    }

    private fun playSelectedJob() {
        val data = selectedNodeData() as? JobNodeData ?: return
        runJobAction(data.pipeline.id, data.job, "Started manual job") { cfg, path ->
            api.playJob(cfg, path, data.job.id)
        }
    }

    private fun openSelectedInBrowser() {
        val url = when (val data = selectedNodeData()) {
            is JobNodeData -> data.job.webUrl
            is PipelineNodeData -> data.pipeline.webUrl
            else -> null
        } ?: return
        BrowserUtil.browse(url)
    }

    private fun runNewPipeline() {
        val (target, config, projectPath) = requireTargetConfig() ?: return
        val defaultRef = target.repo?.currentBranch
            ?: currentBranchPipeline?.ref?.takeIf { it.isNotBlank() }
            ?: recentPipelines.firstOrNull()?.ref?.takeIf { it.isNotBlank() }
            ?: "main"

        if (config.provider == GitProviderType.GITHUB) {
            runAsync {
                val workflows: List<CiWorkflow> = runCatching {
                    api.listTriggerableWorkflows(config, projectPath)
                }.getOrDefault(emptyList())
                SwingUtilities.invokeLater {
                    showRunDialog(config, projectPath, defaultRef, workflows)
                }
            }
        } else {
            showRunDialog(config, projectPath, defaultRef, emptyList())
        }
    }

    private fun showRunDialog(
        config: GitLabConnectionConfig,
        projectPath: String,
        defaultRef: String,
        workflows: List<CiWorkflow>
    ) {
        val dialog = RunPipelineDialog(project, defaultRef, config.provider, workflows)
        if (!dialog.showAndGet()) return
        val ref = dialog.getRef()
        if (ref.isBlank()) {
            notify("Branch or tag ref cannot be empty.", NotificationType.WARNING)
            return
        }
        val vars = dialog.getVariables()
        val workflow = dialog.getSelectedWorkflowIdOrFile()
        runAsync {
            val created = api.triggerPipelineOrWorkflow(config, projectPath, ref, vars, workflow)
            if (created != null) {
                notify("Created ${created.displayTitle()} on $ref (${created.status}).")
            } else {
                notify("Dispatched GitHub workflow on $ref.")
            }
            refreshPipelines()
        }
    }

    private fun retryPipeline(pipeline: Pipeline) {
        val (_, config, projectPath) = requireTargetConfig() ?: return
        runAsync {
            val res = api.retryPipeline(config, projectPath, pipeline.id)
            val msg = if (res != null) {
                "Restarted ${res.displayTitle()} (${res.status})."
            } else {
                "Requested rerun for ${pipeline.displayTitle()}."
            }
            notify(msg)
            refreshPipelines()
        }
    }

    private fun cancelPipeline(pipeline: Pipeline) {
        val (_, config, projectPath) = requireTargetConfig() ?: return
        runAsync {
            val res = api.cancelPipeline(config, projectPath, pipeline.id)
            val msg = if (res != null) {
                "Aborted ${res.displayTitle()} (${res.status})."
            } else {
                "Requested abort for ${pipeline.displayTitle()}."
            }
            notify(msg)
            refreshPipelines()
        }
    }

    private fun runJobAction(
        pipelineId: Long,
        job: Job,
        verb: String,
        action: (GitLabConnectionConfig, String) -> Job?
    ) {
        val (_, config, projectPath) = requireTargetConfig() ?: return
        runAsync {
            val updated = action(config, projectPath)
            val targetName = updated?.name ?: job.name
            val targetId = updated?.id ?: job.id
            notify("$verb '$targetName' (#$targetId).")
            reloadPipelineJobs(pipelineId, expandStagesWhenDone = true)
            refreshPipelines()
        }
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

    companion object {
        private const val CARD_TREE = "tree"
        private const val CARD_EMPTY = "empty"

        val GITLAB_PIPELINE_STATUS_TOPIC = com.intellij.util.messages.Topic.create(
            "GitLab CI Current Branch Pipeline Status",
            GitLabPipelineStatusListener::class.java
        )
    }
}
