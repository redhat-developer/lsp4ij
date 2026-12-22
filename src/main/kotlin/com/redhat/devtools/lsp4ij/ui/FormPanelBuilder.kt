/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.ui

import com.intellij.openapi.ui.DialogPanel
import com.intellij.ui.components.JBLabel
import com.intellij.ui.dsl.builder.Align
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.DslComponentProperty
import com.intellij.ui.dsl.builder.LabelPosition
import com.intellij.ui.dsl.builder.Panel
import com.intellij.ui.dsl.builder.Row
import com.intellij.ui.dsl.builder.VerticalComponentGap
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.dsl.gridLayout.UnscaledGaps
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import org.jetbrains.annotations.ApiStatus
import java.awt.BorderLayout
import java.awt.Dimension
import javax.swing.JButton
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JRadioButton
import javax.swing.JScrollPane
import javax.swing.JSpinner
import javax.swing.JTextField

/**
 * Builds a form, a column of labels and a column of fields, whose panel the Kotlin UI DSL lays out, as IntelliJ's
 * `FormBuilder` did before IntelliJ 2027.1 deprecated it (#2798). The rows are those of `FormBuilder`, so that the
 * pages of LSP4IJ, which add them from Java, keep their order, their labels and their fields; the DSL aligns them as the
 * IDE does. They are spaced as with `FormBuilder`: with a gap above each row but the first, and none below, whatever its
 * component, rather than with the gaps of the DSL above and below a field and none around a panel, which would leave the
 * rows of two panels without a gap between them. A label above its field has the gap which the DSL puts above it, also
 * in the first row.
 *
 * A radio button is in a panel of its own, as the DSL refuses one which is the field of a row outside a button group of
 * the DSL.
 *
 * As with `FormBuilder`, a field which takes the width of the column fills it, but a combo box, a spinner, a button and
 * a text field with a number of columns keep their own width, and a scroll pane fills the height which the panel has
 * left. A label which is given as a text labels its field ([JLabel.getLabelFor]).
 *
 * Unlike `FormBuilder`, which adds each row to its panel at once, the DSL lays out all the rows of a panel when it is
 * created: the panel is created by the first [getPanel], after which no row can be added.
 *
 * The DSL takes the preferred size of a panel for its minimum size, which would keep a tab of the form from becoming
 * smaller than its fields would like, as in a small Settings dialog, and a JSON editor of the form as high as its text.
 * The panel which [getPanel] returns has the minimum size which `FormBuilder` gave it: what the rows which fill the
 * height and the fields which fill the width can give up is taken from its preferred size.
 */
@ApiStatus.Internal
class FormPanelBuilder {

    private val rows = mutableListOf<FormRow>()
    private var leftIndent = 0
    private var panel: FormPanel? = null

    /** Adds a row with the given label at the left of the given field. */
    fun addLabeledComponent(label: String, component: JComponent): FormPanelBuilder =
        addLabeledComponent(createLabel(label, component), component)

    /** Adds a row with the given label at the left of the given field. */
    fun addLabeledComponent(label: JLabel, component: JComponent): FormPanelBuilder =
        add(FormRow(component, label, labelOnTop = false, fillVertically = component is JScrollPane))

    /** Adds a row with the given label at the left of the given field, or above it. */
    fun addLabeledComponent(label: String, component: JComponent, labelOnTop: Boolean): FormPanelBuilder =
        addLabeledComponent(createLabel(label, component), component, labelOnTop)

    /** Adds a row with the given label at the left of the given field, or above it. */
    fun addLabeledComponent(label: JLabel, component: JComponent, labelOnTop: Boolean): FormPanelBuilder =
        add(FormRow(component, label, labelOnTop, fillVertically = component is JScrollPane))

    /** Adds a row with the given label above the given field, which fills the height which the panel has left. */
    fun addLabeledComponentFillVertically(label: String, component: JComponent): FormPanelBuilder =
        add(FormRow(component, createLabel(label, component), labelOnTop = true, fillVertically = true))

    /** Adds a row with the given component, as wide as the labels and the fields. */
    fun addComponent(component: JComponent): FormPanelBuilder =
        add(FormRow(component, fillVertically = component is JScrollPane))

    /**
     * Adds a row with the given component, as wide as the labels and the fields, which fills the height which the
     * panel has left.
     */
    fun addComponentFillVertically(component: JComponent): FormPanelBuilder =
        add(FormRow(component, fillVertically = true))

    /** Adds a row with the given component in the column of the fields, as below the field of the row above. */
    fun addComponentToRightColumn(component: JComponent): FormPanelBuilder =
        add(FormRow(component, rightColumn = true, fillVertically = component is JScrollPane))

    /** Adds a separator, as wide as the labels and the fields. */
    fun addSeparator(): FormPanelBuilder = add(FormRow(separator = true))

    /** Adds a row of the given height, without a component, unscaled. */
    fun addVerticalGap(height: Int): FormPanelBuilder {
        require(height >= 0) { "The height of a vertical gap is negative: $height" }
        return add(FormRow(JPanel(null).apply {
            isOpaque = false
            preferredSize = JBUI.size(0, height)
            minimumSize = JBUI.size(0, height)
        }))
    }

    /**
     * Puts the last row which was added right below the row above, without the gap which the form leaves above a row,
     * as a hint below its field.
     */
    fun withoutGapAbove(): FormPanelBuilder {
        checkNotBuilt()
        check(rows.isNotEmpty()) { "No row was added" }
        check(!rows.last().labelOnTop) { "The DSL puts a gap above a label which is above its field" }
        rows[rows.lastIndex] = rows.last().copy(gapAbove = false)
        return this
    }

    /** Indents the rows by the given width, unscaled. */
    fun setFormLeftIndent(indent: Int): FormPanelBuilder {
        checkNotBuilt()
        leftIndent = indent
        return this
    }

    /**
     * Returns the labels of the rows which have one at the left of their field, in their order, so that the labels of
     * forms which are shown one below the other can be made as wide as each other.
     */
    fun getRowLabels(): List<JLabel> = rows.filter { !it.labelOnTop && !it.rightColumn }.mapNotNull { it.label }

    /** Returns the panel of the form, which the first call creates, after which no row can be added. */
    fun getPanel(): JPanel = panel ?: createPanel().also { panel = it }

    private fun add(row: FormRow): FormPanelBuilder {
        checkNotBuilt()
        require(row.component !is JRadioButton) {
            "The radio button ${(row.component as JRadioButton).text} must be in a panel: the DSL refuses one which is the field of a row"
        }
        rows += row
        return this
    }

    private fun checkNotBuilt() {
        check(panel == null) { "The panel of the form was created: a row can no longer be added" }
    }

    private fun createPanel(): FormPanel {
        rows.forEachIndexed { index, row ->
            val gap = if (row.label != null && row.labelOnTop) {
                // Below the label, which the DSL puts above the component, with the gap above the row above it
                VerticalComponentGap(top = true, bottom = false)
            } else {
                VerticalComponentGap(top = index > 0 && row.gapAbove, bottom = false)
            }
            listOfNotNull(row.component, row.label.takeIf { !row.labelOnTop })
                .forEach { it.putClientProperty(DslComponentProperty.VERTICAL_COMPONENT_GAP, gap) }
        }
        rows.filter { it.label?.labelFor != null }.forEach {
            // The label keeps the field which it labels, as with FormBuilder, rather than the one which the DSL takes, as
            // the text field of a field with a browse button
            it.component?.putClientProperty(DslComponentProperty.SKIP_LABEL_FOR_ASSIGNMENT, true)
        }
        rows.mapNotNull { it.component }
            .filter { (it is JPanel || it is JLabel) && it.getClientProperty(DslComponentProperty.VISUAL_PADDINGS) == null }
            .forEach {
                // The border of a panel or of a label indents what it shows, as with FormBuilder, rather than being
                // the visual paddings of the DSL, which, as the focus ring of a field, it draws outside the column:
                // the fields of an attach start under the text of Attach rather than under its radio button
                it.putClientProperty(DslComponentProperty.VISUAL_PADDINGS, UnscaledGaps.EMPTY)
            }
        val form = panel {
            rows.forEach { addRow(it) }
        }
        if (leftIndent > 0) {
            // On the form, so that a border which the panel is given, as a title, keeps it
            form.border = JBUI.Borders.emptyLeft(leftIndent)
        }
        return FormPanel(form)
    }

    /**
     * The panel of the form, which has the form which the DSL lays out, with the minimum size which `FormBuilder` gave
     * it rather than the preferred size which the DSL gives.
     */
    private inner class FormPanel(private val form: DialogPanel) : JPanel(BorderLayout()) {

        init {
            add(form, BorderLayout.CENTER)
        }

        override fun getMinimumSize(): Dimension {
            if (isMinimumSizeSet) {
                return super.getMinimumSize()
            }
            val shown = rows.filter { it.component?.isVisible == true }
            // A row which fills the height gives up its height down to the minimum height of its component
            val height = shown.filter { it.fillVertically }
                .sumOf { (it.component!!.preferredSize.height - it.component.minimumSize.height).coerceAtLeast(0) }
            // A field which fills the width of its column gives it up down to its minimum width, as the others allow
            val width = (shown.maxOfOrNull { it.preferredWidth() } ?: 0) - (shown.maxOfOrNull { it.minimumWidth() } ?: 0)
            val preferred = form.preferredSize
            val insets = insets
            return Dimension(preferred.width - width.coerceAtLeast(0) + insets.left + insets.right,
                preferred.height - height + insets.top + insets.bottom)
        }

        private fun FormRow.preferredWidth(): Int = labelWidth() + component!!.preferredSize.width

        private fun FormRow.minimumWidth(): Int = labelWidth() + component!!.let {
            if (fillVertically || fillsWidth(it)) it.minimumSize.width else it.preferredSize.width
        }

        // The width of the column of the labels, which a row with a label at the left of its field, or a component in
        // the column of the fields, has at the left of its component
        private fun FormRow.labelWidth(): Int = if ((label != null && !labelOnTop) || rightColumn) labelsWidth() else 0

        private fun labelsWidth(): Int = rows.filter { !it.labelOnTop && it.label?.isVisible == true }
            .maxOfOrNull { it.label!!.preferredSize.width } ?: 0
    }

    private fun Panel.addRow(row: FormRow) {
        if (row.separator) {
            separator()
            return
        }
        val component = checkNotNull(row.component)
        val label = row.label
        val content: Row.() -> Unit = {
            val cell = cell(component)
            when {
                row.fillVertically -> cell.align(Align.FILL)
                fillsWidth(component) -> cell.align(AlignX.FILL)
            }
            if (label != null && row.labelOnTop) {
                cell.label(label, LabelPosition.TOP)
            }
        }
        val dslRow = when {
            label != null && !row.labelOnTop -> row(label, content)
            row.rightColumn -> row("", content)
            else -> row(null as JLabel?, content)
        }
        if (row.fillVertically) {
            dslRow.resizableRow()
        }
    }

    /**
     * A row of the form: a component, with its label at its left, its label above it, or without a label, as wide as
     * the labels and the fields or in the column of the fields; or a separator.
     */
    private data class FormRow(
        val component: JComponent? = null,
        val label: JLabel? = null,
        val labelOnTop: Boolean = false,
        val rightColumn: Boolean = false,
        val fillVertically: Boolean = false,
        val separator: Boolean = false,
        val gapAbove: Boolean = true,
    )

    private companion object {

        fun createLabel(text: String, component: JComponent): JLabel =
            JBLabel(UIUtil.replaceMnemonicAmpersand(text)).apply { labelFor = component }

        /** Whether the field fills the width of its column, as with `FormBuilder`. */
        fun fillsWidth(component: JComponent): Boolean =
            !(component is JComboBox<*> || component is JSpinner || component is JButton
                    || component is JTextField && component.columns != 0)
    }
}
