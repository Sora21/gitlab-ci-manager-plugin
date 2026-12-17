package com.local.gitlabci.ui

import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.FormBuilder
import com.local.gitlabci.model.CiVariable
import com.local.gitlabci.model.CiWorkflow
import com.local.gitlabci.model.GitProviderType
import java.awt.Dimension
import javax.swing.JComboBox
import javax.swing.JComponent

class RunPipelineDialog(
    project: Project,
    defaultRef: String = "main",
    private val provider: GitProviderType = GitProviderType.GITLAB,
    workflows: List<CiWorkflow> = emptyList()
) : DialogWrapper(project) {

    private val workflowCombo = JComboBox<CiWorkflow>().apply {
        workflows.forEach { addItem(it) }
    }
    private val workflowFileField = JBTextField("ci.yml")
    private val hasWorkflowChoices = workflows.isNotEmpty()

    private val refField = JBTextField(defaultRef)
    private val varsArea = JBTextArea(6, 40).apply {
        toolTipText = "One KEY=VALUE pair per line"
    }

    init {
        title = if (provider == GitProviderType.GITHUB) "Run GitHub Workflow" else "Run New GitLab Pipeline"
        init()
    }

    override fun createCenterPanel(): JComponent {
        val scrollPane = JBScrollPane(varsArea).apply {
            preferredSize = Dimension(420, 140)
        }
        val builder = FormBuilder.createFormBuilder()
        if (provider == GitProviderType.GITHUB) {
            if (hasWorkflowChoices) {
                builder.addLabeledComponent("Workflow:", workflowCombo, 1, false)
            } else {
                builder.addLabeledComponent("Workflow File or ID (e.g. ci.yml):", workflowFileField, 1, false)
            }
        }
        val varsLabel = if (provider == GitProviderType.GITHUB) {
            "Workflow Inputs (KEY=VALUE, one per line):"
        } else {
            "CI Variables (KEY=VALUE, one per line):"
        }
        return builder
            .addLabeledComponent("Branch or Tag (ref):", refField, 1, false)
            .addLabeledComponent(varsLabel, scrollPane, 1, true)
            .panel
    }

    fun getRef(): String = refField.text.trim()

    fun getSelectedWorkflowIdOrFile(): String? {
        if (provider != GitProviderType.GITHUB) return null
        return if (hasWorkflowChoices) {
            val selected = workflowCombo.selectedItem as? CiWorkflow ?: return null
            selected.id.toString()
        } else {
            workflowFileField.text.trim()
        }
    }

    fun getVariables(): List<CiVariable> {
        return varsArea.text
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") && it.contains("=") }
            .map { line ->
                val idx = line.indexOf('=')
                CiVariable(
                    key = line.substring(0, idx).trim(),
                    value = line.substring(idx + 1).trim()
                )
            }
            .toList()
    }
}
