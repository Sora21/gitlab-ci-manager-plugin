package com.local.gitlabci.ui

import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.FormBuilder
import com.local.gitlabci.model.CiVariable
import java.awt.Dimension
import javax.swing.JComponent

class RunPipelineDialog(project: Project, defaultRef: String = "main") : DialogWrapper(project) {

    private val refField = JBTextField(defaultRef)
    private val varsArea = JBTextArea(6, 40).apply {
        toolTipText = "One KEY=VALUE pair per line"
    }

    init {
        title = "Run New GitLab Pipeline"
        init()
    }

    override fun createCenterPanel(): JComponent {
        val scrollPane = JBScrollPane(varsArea).apply {
            preferredSize = Dimension(420, 140)
        }
        return FormBuilder.createFormBuilder()
            .addLabeledComponent("Branch or Tag (ref):", refField, 1, false)
            .addLabeledComponent("CI Variables (KEY=VALUE, one per line):", scrollPane, 1, true)
            .panel
    }

    fun getRef(): String = refField.text.trim()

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
