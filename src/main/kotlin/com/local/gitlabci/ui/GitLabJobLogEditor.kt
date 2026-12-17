package com.local.gitlabci.ui

import com.intellij.execution.filters.TextConsoleBuilderFactory
import com.intellij.execution.process.AnsiEscapeDecoder
import com.intellij.execution.ui.ConsoleView
import com.intellij.execution.ui.ConsoleViewContentType
import com.intellij.icons.AllIcons
import com.intellij.ide.BrowserUtil
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorPolicy
import com.intellij.openapi.fileEditor.FileEditorProvider
import com.intellij.openapi.fileEditor.FileEditorState
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.LightVirtualFile
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.util.concurrency.AppExecutorUtil
import com.intellij.util.ui.JBUI
import com.local.gitlabci.api.CiProviderClient
import com.local.gitlabci.api.GitLabConnectionConfig
import com.local.gitlabci.model.GitProviderType
import com.local.gitlabci.model.Job
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.awt.Font
import java.beans.PropertyChangeListener
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.SwingUtilities

class GitLabJobLogVirtualFile(
    val config: GitLabConnectionConfig,
    val projectPath: String,
    val pipelineId: Long,
    var job: Job
) : LightVirtualFile("${job.stage}:${job.name} (#${job.id})", PlainTextFileType.INSTANCE, "") {

    init {
        isWritable = false
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is GitLabJobLogVirtualFile) return false
        return config.baseUrl == other.config.baseUrl &&
            projectPath == other.projectPath &&
            job.id == other.job.id
    }

    override fun hashCode(): Int {
        var result = config.baseUrl.hashCode()
        result = 31 * result + projectPath.hashCode()
        result = 31 * result + job.id.hashCode()
        return result
    }
}

class GitLabJobLogFileEditorProvider : FileEditorProvider, DumbAware {
    override fun accept(project: Project, file: VirtualFile): Boolean = file is GitLabJobLogVirtualFile

    override fun createEditor(project: Project, file: VirtualFile): FileEditor {
        return GitLabJobLogFileEditor(project, file as GitLabJobLogVirtualFile)
    }

    override fun getEditorTypeId(): String = "gitlab-ci-job-log-editor"

    override fun getPolicy(): FileEditorPolicy = FileEditorPolicy.HIDE_DEFAULT_EDITOR
}

class GitLabJobLogFileEditor(
    private val project: Project,
    private val logFile: GitLabJobLogVirtualFile
) : UserDataHolderBase(), FileEditor {

    private val api = CiProviderClient()
    private val console: ConsoleView = TextConsoleBuilderFactory.getInstance().createBuilder(project).console
    private val ansiDecoder = AnsiEscapeDecoder()

    private var currentJob: Job = logFile.job
    private var lastCleanedText: String = ""
    private var pollFuture: ScheduledFuture<*>? = null
    @Volatile
    private var disposed = false

    private val statusLabel = JBLabel().apply {
        font = font.deriveFont(Font.BOLD)
    }
    private val metaLabel = JBLabel()

    private val refreshButton = JButton("Refresh", AllIcons.Actions.Refresh)
    private val retryButton = JButton("Restart", AllIcons.Actions.Restart)
    private val cancelButton = JButton("Abort", AllIcons.Actions.Cancel)
    private val playButton = JButton("Play", AllIcons.Actions.Execute)
    private val openWebButton = JButton("Open in ${logFile.config.provider.displayName}", AllIcons.Ide.External_link_arrow)
    private val autoRefreshCheckBox = JBCheckBox("Auto-refresh", GitLabStatusPresentation.isActiveStatus(currentJob.status))

    private val rootPanel = JPanel(BorderLayout())

    init {
        Disposer.register(this, console)

        val infoPanel = JPanel(FlowLayout(FlowLayout.LEFT, 8, 4)).apply {
            add(statusLabel)
            add(metaLabel)
        }

        val actionsPanel = JPanel(FlowLayout(FlowLayout.RIGHT, 6, 4)).apply {
            add(autoRefreshCheckBox)
            add(refreshButton)
            add(playButton)
            add(retryButton)
            add(cancelButton)
            add(openWebButton)
        }

        val header = JPanel(BorderLayout()).apply {
            border = JBUI.Borders.customLineBottom(JBUI.CurrentTheme.ToolWindow.borderColor())
            add(infoPanel, BorderLayout.WEST)
            add(actionsPanel, BorderLayout.EAST)
        }

        rootPanel.add(header, BorderLayout.NORTH)
        rootPanel.add(console.component, BorderLayout.CENTER)

        refreshButton.addActionListener { refreshJobAndTrace() }
        retryButton.addActionListener { runJobAction("Restarted") { api.retryJob(logFile.config, logFile.projectPath, currentJob.id) } }
        cancelButton.addActionListener {
            runJobAction("Aborted") {
                api.cancelJob(logFile.config, logFile.projectPath, currentJob.id, currentJob.runId ?: logFile.pipelineId)
            }
        }
        playButton.addActionListener { runJobAction("Started manual job") { api.playJob(logFile.config, logFile.projectPath, currentJob.id) } }
        openWebButton.addActionListener {
            currentJob.webUrl?.let { BrowserUtil.browse(it) }
        }
        autoRefreshCheckBox.addActionListener { updatePollingState() }

        updateHeaderUi()
        refreshJobAndTrace()
        updatePollingState()
    }

    private fun updateHeaderUi() {
        statusLabel.icon = GitLabStatusPresentation.iconForStatus(currentJob.status)
        statusLabel.text = "${currentJob.stage} / ${currentJob.name} (#${currentJob.id})"

        val statusText = GitLabStatusPresentation.displayStatus(currentJob.status)
        val durationText = GitLabStatusPresentation.formatDuration(currentJob.duration)
            .takeIf { it.isNotBlank() }?.let { " • $it" } ?: ""
        metaLabel.text = "[$statusText$durationText] • ${logFile.projectPath}"

        retryButton.isEnabled = GitLabStatusPresentation.canRetry(currentJob.status)
        cancelButton.isEnabled = GitLabStatusPresentation.canCancel(currentJob.status)
        if (logFile.config.provider == GitProviderType.GITHUB) {
            cancelButton.toolTipText = "Abort workflow run"
        }
        playButton.isVisible = logFile.config.provider == GitProviderType.GITLAB && GitLabStatusPresentation.canPlay(currentJob.status)
        openWebButton.isEnabled = !currentJob.webUrl.isNullOrBlank()
    }

    private fun updatePollingState() {
        pollFuture?.cancel(false)
        pollFuture = null
        if (!disposed && autoRefreshCheckBox.isSelected && GitLabStatusPresentation.isActiveStatus(currentJob.status)) {
            pollFuture = AppExecutorUtil.getAppScheduledExecutorService().scheduleWithFixedDelay(
                {
                    if (!disposed && autoRefreshCheckBox.isSelected) {
                        refreshJobAndTrace()
                    }
                },
                4,
                4,
                TimeUnit.SECONDS
            )
        }
    }

    private fun refreshJobAndTrace() {
        if (disposed) return
        ApplicationManager.getApplication().executeOnPooledThread {
            if (disposed) return@executeOnPooledThread
            try {
                val updatedJob = api.getJob(logFile.config, logFile.projectPath, currentJob.id)
                val rawTrace = api.getJobTrace(logFile.config, logFile.projectPath, currentJob.id)
                val cleaned = GitLabStatusPresentation.cleanTraceForConsole(rawTrace)

                SwingUtilities.invokeLater {
                    if (disposed) return@invokeLater
                    currentJob = updatedJob
                    logFile.job = updatedJob
                    updateHeaderUi()
                    renderTrace(cleaned)
                    if (!GitLabStatusPresentation.isActiveStatus(updatedJob.status)) {
                        pollFuture?.cancel(false)
                        pollFuture = null
                    }
                }
            } catch (ex: Exception) {
                SwingUtilities.invokeLater {
                    if (!disposed && lastCleanedText.isEmpty()) {
                        console.print("Failed to load job log: ${ex.message}\n", ConsoleViewContentType.ERROR_OUTPUT)
                    }
                }
            }
        }
    }

    private fun renderTrace(cleaned: String) {
        if (cleaned.isBlank()) {
            if (lastCleanedText.isEmpty()) {
                console.clear()
                console.print("(empty log — job may not have started or log was erased)\n", ConsoleViewContentType.SYSTEM_OUTPUT)
            }
            return
        }

        if (lastCleanedText.isNotEmpty() && cleaned.startsWith(lastCleanedText)) {
            val delta = cleaned.substring(lastCleanedText.length)
            if (delta.isNotEmpty()) {
                printAnsi(delta)
            }
        } else if (cleaned != lastCleanedText) {
            console.clear()
            printAnsi(cleaned)
        }
        lastCleanedText = cleaned
    }

    private fun printAnsi(text: String) {
        ansiDecoder.escapeText(text, com.intellij.execution.process.ProcessOutputTypes.STDOUT) { chunk, attributes ->
            console.print(chunk, ConsoleViewContentType.getConsoleViewType(attributes))
        }
    }

    private fun runJobAction(verb: String, action: () -> Job?) {
        ApplicationManager.getApplication().executeOnPooledThread {
            try {
                val updated = action() ?: currentJob
                SwingUtilities.invokeLater {
                    if (disposed) return@invokeLater
                    currentJob = updated
                    logFile.job = updated
                    lastCleanedText = ""
                    if (GitLabStatusPresentation.isActiveStatus(updated.status)) {
                        autoRefreshCheckBox.isSelected = true
                    }
                    updateHeaderUi()
                    updatePollingState()
                    notify("$verb '${updated.name}' (#${updated.id}).", NotificationType.INFORMATION)
                    refreshJobAndTrace()
                    project.messageBus.syncPublisher(GITLAB_JOB_CHANGED_TOPIC).onJobChanged(updated)
                }
            } catch (ex: Exception) {
                notify(ex.message ?: ex.javaClass.simpleName, NotificationType.ERROR)
            }
        }
    }

    private fun notify(message: String, type: NotificationType) {
        SwingUtilities.invokeLater {
            NotificationGroupManager.getInstance()
                .getNotificationGroup("GitLab CI Notifications")
                .createNotification("GitLab CI", message, type)
                .notify(project)
        }
    }

    override fun getComponent(): JComponent = rootPanel
    override fun getPreferredFocusedComponent(): JComponent = console.component
    override fun getName(): String = "Job Log"
    override fun setState(state: FileEditorState) {}
    override fun isModified(): Boolean = false
    override fun isValid(): Boolean = true
    override fun addPropertyChangeListener(listener: PropertyChangeListener) {}
    override fun removePropertyChangeListener(listener: PropertyChangeListener) {}
    override fun getFile(): VirtualFile = logFile

    override fun dispose() {
        disposed = true
        pollFuture?.cancel(false)
        pollFuture = null
    }

    companion object {
        val GITLAB_JOB_CHANGED_TOPIC = com.intellij.util.messages.Topic.create(
            "GitLab CI Job Changed",
            GitLabJobChangedListener::class.java
        )

        fun openJobLog(project: Project, config: GitLabConnectionConfig, projectPath: String, pipelineId: Long, job: Job) {
            val file = GitLabJobLogVirtualFile(config, projectPath, pipelineId, job)
            FileEditorManager.getInstance(project).openFile(file, true)
        }
    }
}

fun interface GitLabJobChangedListener {
    fun onJobChanged(job: Job)
}
