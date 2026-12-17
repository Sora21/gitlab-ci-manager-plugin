package com.local.gitlabci.ui

import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.StatusBar
import com.intellij.openapi.wm.StatusBarWidget
import com.intellij.openapi.wm.StatusBarWidgetFactory
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.util.Consumer
import com.local.gitlabci.git.ResolvedTarget
import com.local.gitlabci.model.Pipeline
import java.awt.Component
import java.awt.event.MouseEvent

class GitLabPipelineStatusBarWidgetFactory : StatusBarWidgetFactory {
    override fun getId(): String = ID

    override fun getDisplayName(): String = "GitLab CI Pipeline Status"

    override fun isAvailable(project: Project): Boolean = true

    override fun createWidget(project: Project): StatusBarWidget = GitLabPipelineStatusBarWidget(project)

    companion object {
        const val ID = "GitLabCiPipelineStatusWidget"
    }
}

class GitLabPipelineStatusBarWidget(private val project: Project) :
    StatusBarWidget,
    StatusBarWidget.TextPresentation {

    private var statusBar: StatusBar? = null
    private var currentTarget: ResolvedTarget? = null
    private var currentPipeline: Pipeline? = null

    init {
        project.messageBus.connect(this).subscribe(
            GitLabToolWindowPanel.GITLAB_PIPELINE_STATUS_TOPIC,
            GitLabPipelineStatusListener { target, pipeline ->
                currentTarget = target
                currentPipeline = pipeline
                statusBar?.updateWidget(ID())
            }
        )
    }

    override fun ID(): String = GitLabPipelineStatusBarWidgetFactory.ID

    override fun getPresentation(): StatusBarWidget.WidgetPresentation = this

    override fun install(statusBar: StatusBar) {
        this.statusBar = statusBar
    }

    override fun dispose() {
        statusBar = null
    }

    override fun getText(): String {
        val providerName = currentTarget?.account?.provider?.displayName ?: "CI"
        val pipeline = currentPipeline ?: return if (currentTarget != null) "$providerName: no runs" else "GitLab / GitHub CI"
        val status = GitLabStatusPresentation.displayStatus(pipeline.status)
        val prefix = when (pipeline.status.lowercase()) {
            "success" -> "✓"
            "failed" -> "✗"
            "running", "pending" -> "●"
            "manual" -> "▶"
            "canceled" -> "⊘"
            else -> "•"
        }
        return "$providerName: $prefix $status (#${pipeline.iid ?: pipeline.id})"
    }

    override fun getAlignment(): Float = Component.LEFT_ALIGNMENT

    override fun getTooltipText(): String {
        val target = currentTarget ?: return "Click to open GitLab / GitHub CI sidebar"
        val providerName = target.account.provider.displayName
        val pipeline = currentPipeline
        return if (pipeline != null) {
            "$providerName ${target.projectIdOrPath} — ${pipeline.displayTitle()} (${pipeline.ref}): " +
                "${GitLabStatusPresentation.displayStatus(pipeline.status)}. Click to open CI sidebar."
        } else {
            "$providerName ${target.projectIdOrPath} — No runs found. Click to open CI sidebar."
        }
    }

    override fun getClickConsumer(): Consumer<MouseEvent> = Consumer {
        ToolWindowManager.getInstance(project).getToolWindow("GitLab CI")?.show()
    }
}
