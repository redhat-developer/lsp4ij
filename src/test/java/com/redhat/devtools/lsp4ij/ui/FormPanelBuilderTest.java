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
package com.redhat.devtools.lsp4ij.ui;

import com.intellij.openapi.ui.ComboBox;
import com.intellij.openapi.ui.TextFieldWithBrowseButton;
import com.intellij.testFramework.LightPlatformTestCase;
import com.intellij.ui.IdeBorderFactory;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.components.JBTextArea;
import com.intellij.ui.components.JBTextField;
import com.intellij.ui.scale.JBUIScale;
import com.intellij.util.ui.JBUI;
import org.jetbrains.annotations.NotNull;

import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.JSpinner;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.Rectangle;
import java.util.List;

/**
 * The form which {@link FormPanelBuilder} builds with the Kotlin UI DSL, in place of IntelliJ's deprecated
 * {@code FormBuilder} (#2798), keeps what the pages of LSP4IJ took from {@code FormBuilder}: the labels of the fields,
 * the rows without a gap below a field, a minimum size below the preferred one, and the indent of the form.
 */
public class FormPanelBuilderTest extends LightPlatformTestCase {

    public void testALabelGivenAsATextLabelsItsField() {
        var field = new JBTextField();
        var panel = new FormPanelBuilder().addLabeledComponent("Name:", field).getPanel();

        JLabel label = label(panel, "Name:");
        assertSame(field, label.getLabelFor());
    }

    public void testALabelKeepsTheFieldWhichItLabels() {
        // A field with a browse button, whose text field the DSL would take for the field of the label
        var field = new TextFieldWithBrowseButton();
        var label = new JBLabel("Working directory:");
        label.setLabelFor(field);

        new FormPanelBuilder().addLabeledComponent(label, field).getPanel();

        assertSame(field, label.getLabelFor());
    }

    public void testNoRowCanBeAddedOnceThePanelIsCreated() {
        var builder = new FormPanelBuilder().addComponent(new JBLabel("First"));
        builder.getPanel();

        assertThrows(IllegalStateException.class, () -> builder.addComponent(new JBLabel("Second")));
        assertSame("The panel is created once", builder.getPanel(), builder.getPanel());
    }

    public void testTheRowLabelsAreTheLabelsAtTheLeftOfTheirFields() {
        var name = new JBLabel("Name:");
        var command = new JBLabel("Command:");
        var builder = new FormPanelBuilder()
                .addLabeledComponent(name, new JBTextField())
                .addLabeledComponent(command, new JBScrollPane(new JBTextArea()), true)
                .addComponentToRightColumn(new JBLabel("A hint"))
                .addComponent(new JBLabel("A row"));

        assertEquals(List.of(name), builder.getRowLabels());
    }

    public void testARowWhichFillsTheHeightGivesUpItsHeightDownToTheMinimumHeightOfItsComponent() {
        var area = new JBScrollPane(new JBTextArea());
        area.setPreferredSize(new Dimension(JBUIScale.scale(300), JBUIScale.scale(400)));
        area.setMinimumSize(new Dimension(JBUIScale.scale(100), JBUIScale.scale(50)));
        var panel = new FormPanelBuilder()
                .addLabeledComponent("Name:", new JBTextField())
                .addComponentFillVertically(area)
                .getPanel();

        // The DSL takes the preferred size of a panel for its minimum size
        int preferredHeight = panel.getPreferredSize().height;
        assertEquals(preferredHeight - JBUIScale.scale(350), panel.getMinimumSize().height);

        // And lays the row out at that height
        layOut(panel, panel.getMinimumSize());
        assertEquals(JBUIScale.scale(50), area.getHeight());
    }

    public void testARowWithoutGapAboveIsRightBelowTheRowAbove() {
        var field = new JBLabel("A field");
        var hint = new JBLabel("Its hint");
        var other = new JBLabel("Another field");
        var panel = new FormPanelBuilder()
                .addComponent(field)
                .addComponent(hint).withoutGapAbove()
                .addComponent(other)
                .getPanel();

        layOut(panel, panel.getPreferredSize());

        Rectangle fieldBounds = boundsIn(panel, field);
        Rectangle hintBounds = boundsIn(panel, hint);
        Rectangle otherBounds = boundsIn(panel, other);
        assertEquals("The hint is right below the field", fieldBounds.y + fieldBounds.height, hintBounds.y);
        assertTrue("The DSL leaves a gap above another row",
                otherBounds.y > hintBounds.y + hintBounds.height);
    }

    public void testARowOfAPanelHasAGapAboveAsARowOfAField() {
        // As the row which tells where a server is stored, above the row of its check boxes, which the DSL would put
        // right below each other, as it leaves no gap around a panel
        var storedIn = new JPanel();
        storedIn.setPreferredSize(new Dimension(JBUIScale.scale(200), JBUIScale.scale(20)));
        var checkBoxes = new JPanel();
        checkBoxes.setPreferredSize(new Dimension(JBUIScale.scale(200), JBUIScale.scale(20)));
        var panel = new FormPanelBuilder()
                .addComponent(storedIn)
                .addComponent(checkBoxes)
                .getPanel();

        layOut(panel, panel.getPreferredSize());

        Rectangle storedInBounds = boundsIn(panel, storedIn);
        assertEquals("The first row is at the top", 0, storedInBounds.y);
        assertTrue("A gap is above the second row",
                boundsIn(panel, checkBoxes).y > storedInBounds.y + storedInBounds.height);
    }

    public void testARadioButtonIsRefusedAsTheFieldOfARow() {
        // The DSL would refuse it only once the panel is created, far from the row which added it
        var builder = new FormPanelBuilder();

        assertThrows(IllegalArgumentException.class, () -> builder.addComponent(new JRadioButton("Attach")));
    }

    public void testTheGapAboveARowCanNoLongerBeRemovedOnceThePanelIsCreated() {
        var builder = new FormPanelBuilder().addComponent(new JBLabel("First")).addComponent(new JBLabel("Second"));
        builder.getPanel();

        assertThrows(IllegalStateException.class, builder::withoutGapAbove);
    }

    public void testANegativeVerticalGapIsRefused() {
        // FormBuilder took -1 for a gap which fills the height which the panel has left
        assertThrows(IllegalArgumentException.class, () -> new FormPanelBuilder().addVerticalGap(-1));
    }

    public void testAVerticalGapIsAsHighAsAskedBetweenTheGapsOfItsRows() {
        var first = panelOfHeight(20);
        var second = panelOfHeight(20);
        var withoutGap = new FormPanelBuilder().addComponent(first).addComponent(second).getPanel();
        layOut(withoutGap, withoutGap.getPreferredSize());
        int rowGap = boundsIn(withoutGap, second).y - bottomIn(withoutGap, first);

        var above = panelOfHeight(20);
        var below = panelOfHeight(20);
        var withGap = new FormPanelBuilder().addComponent(above).addVerticalGap(20).addComponent(below).getPanel();
        layOut(withGap, withGap.getPreferredSize());

        // As with FormBuilder, the row of the gap has the gap of a row above it
        assertTrue("Two rows have a gap between them", rowGap > 0);
        assertEquals(2 * rowGap + JBUIScale.scale(20), boundsIn(withGap, below).y - bottomIn(withGap, above));
    }

    public void testAFieldWhichFillsTheColumnIsAsWideAsItAndTheOthersKeepTheirWidth() {
        // As with FormBuilder
        var comboBox = new ComboBox<>(new String[]{"verbose"});
        var spinner = new JSpinner();
        var button = new JButton("Edit...");
        var port = new JBTextField(5);
        var name = new JBTextField();
        var panel = new FormPanelBuilder()
                .addLabeledComponent("Trace:", comboBox)
                .addLabeledComponent("Timeout:", spinner)
                .addLabeledComponent("Debug adapter:", button)
                .addLabeledComponent("Port:", port)
                .addLabeledComponent("Name:", name)
                .getPanel();

        layOut(panel, new Dimension(panel.getPreferredSize().width + JBUIScale.scale(300),
                panel.getPreferredSize().height));

        for (JComponent field : List.of(comboBox, spinner, button, port)) {
            assertEquals(field + " keeps its width", field.getPreferredSize().width, field.getWidth());
        }
        assertTrue("The name fills the column", name.getWidth() > name.getPreferredSize().width + JBUIScale.scale(200));
    }

    public void testAFieldWhichFillsTheColumnGivesUpItsWidthDownToItsMinimumWidth() {
        var name = new JBTextField();
        name.setPreferredSize(new Dimension(JBUIScale.scale(400), name.getPreferredSize().height));
        name.setMinimumSize(new Dimension(JBUIScale.scale(50), name.getPreferredSize().height));
        var comboBox = new ComboBox<>(new String[]{"verbose"});
        var panel = new FormPanelBuilder()
                .addLabeledComponent("Name:", name)
                .addLabeledComponent("Trace:", comboBox)
                .getPanel();

        // The drop-down keeps its width: the column is as wide as the wider of it and of the minimum width of the name.
        // How the DSL lays the form out at that width differs: 2025.3 makes all the fields narrower, 2026.1 and later
        // none narrower than its minimum width
        int givenUp = JBUIScale.scale(400) - Math.max(JBUIScale.scale(50), comboBox.getPreferredSize().width);
        assertEquals(panel.getPreferredSize().width - givenUp, panel.getMinimumSize().width);
    }

    public void testAHiddenRowWhichFillsTheHeightGivesUpNoHeight() {
        var area = new JBScrollPane(new JBTextArea());
        area.setPreferredSize(new Dimension(JBUIScale.scale(300), JBUIScale.scale(400)));
        area.setMinimumSize(new Dimension(JBUIScale.scale(100), JBUIScale.scale(50)));
        var panel = new FormPanelBuilder()
                .addLabeledComponent("Name:", new JBTextField())
                .addComponentFillVertically(area)
                .getPanel();

        // As the command of a language server which the IDE attaches to
        area.setVisible(false);

        assertEquals(panel.getPreferredSize().height, panel.getMinimumSize().height);
    }

    public void testALabeledRowWhichFillsTheHeightTakesTheHeightWhichThePanelHasLeft() {
        var area = new JBScrollPane(new JBTextArea());
        var panel = new FormPanelBuilder()
                .addLabeledComponent("Name:", new JBTextField())
                .addLabeledComponentFillVertically("Initialization options:", area)
                .getPanel();
        layOut(panel, panel.getPreferredSize());
        int height = area.getHeight();

        layOut(panel, new Dimension(panel.getPreferredSize().width,
                panel.getPreferredSize().height + JBUIScale.scale(200)));

        assertEquals(height + JBUIScale.scale(200), area.getHeight());
    }

    public void testARowInTheColumnOfTheFieldsStartsWithTheFieldsAndARowWithoutLabelWithTheLabels() {
        var field = new JBTextField();
        var hint = new JBLabel("A hint");
        var row = new JBLabel("A row");
        var panel = new FormPanelBuilder()
                .addLabeledComponent("Working directory:", field)
                .addComponentToRightColumn(hint)
                .addComponent(row)
                .getPanel();

        layOut(panel, panel.getPreferredSize());

        // The DSL lines up what a field shows, without the border of its focus around it
        Rectangle label = boundsIn(panel, label(panel, "Working directory:"));
        assertTrue("The hint is in the column of the fields", boundsIn(panel, hint).x >= label.x + label.width);
        assertTrue("The hint starts where its field starts",
                Math.abs(boundsIn(panel, hint).x - boundsIn(panel, field).x) <= JBUIScale.scale(6));
        assertEquals("The row starts where the label starts", label.x, boundsIn(panel, row).x);
    }

    public void testALabelAboveItsFieldIsRightAboveIt() {
        var name = new JBTextField();
        var command = new JBScrollPane(new JBTextArea());
        var builder = new FormPanelBuilder()
                .addLabeledComponent("Name:", name)
                .addLabeledComponent("Command:", command, true);
        // The DSL puts a gap above such a label
        assertThrows(IllegalStateException.class, builder::withoutGapAbove);
        var panel = builder.getPanel();

        layOut(panel, panel.getPreferredSize());

        var label = label(panel, "Command:");
        assertSame(command, label.getLabelFor());
        assertTrue("The label is below the row above", boundsIn(panel, label).y > bottomIn(panel, name));
        assertTrue("The command is below its label", boundsIn(panel, command).y >= bottomIn(panel, label));
        assertEquals("The command starts where its label starts", boundsIn(panel, label).x, boundsIn(panel, command).x);
    }

    public void testTheBorderOfAPanelOrOfALabelIndentsWhatItShows() {
        // As the fields of an attach, under the text of Attach, and the files of a group of changes, under its check box
        var field = new JBTextField();
        var fields = new JPanel(new BorderLayout());
        fields.add(field, BorderLayout.CENTER);
        fields.setBorder(JBUI.Borders.emptyLeft(24));
        var files = new JBLabel("1 change in a.txt");
        files.setBorder(JBUI.Borders.emptyLeft(24));
        var row = new JBLabel("Rename a");
        var panel = new FormPanelBuilder()
                .addComponent(row)
                .addComponent(fields)
                .addComponent(files)
                .getPanel();

        layOut(panel, panel.getPreferredSize());

        int x = boundsIn(panel, row).x;
        assertEquals("The panel starts in the column", x, boundsIn(panel, fields).x);
        assertEquals("Its field is indented by its border", x + JBUIScale.scale(24), boundsIn(panel, field).x);
        assertEquals("The label starts in the column", x, boundsIn(panel, files).x);
    }

    public void testTheIndentOfTheFormStaysWithABorderOfThePanel() {
        var field = new JBLabel("A field");
        var panel = new FormPanelBuilder()
                .setFormLeftIndent(10)
                .addComponent(field)
                .getPanel();
        // As the title of the settings of a debug adapter of a plugin
        panel.setBorder(IdeBorderFactory.createTitledBorder("Title"));

        layOut(panel, panel.getPreferredSize());

        assertTrue("The field is indented inside the border",
                boundsIn(panel, field).x >= panel.getInsets().left + JBUIScale.scale(10));
    }

    private static @NotNull JLabel label(@NotNull Container panel, @NotNull String text) {
        for (Component component : panel.getComponents()) {
            if (component instanceof JLabel label && text.equals(label.getText())) {
                return label;
            }
            if (component instanceof Container container && !(component instanceof JLabel)) {
                try {
                    return label(container, text);
                } catch (AssertionError ignored) {
                    // In another container
                }
            }
        }
        throw new AssertionError("No label " + text);
    }

    private static @NotNull JPanel panelOfHeight(int height) {
        var panel = new JPanel();
        panel.setPreferredSize(new Dimension(JBUIScale.scale(100), JBUIScale.scale(height)));
        return panel;
    }

    private static int bottomIn(@NotNull JComponent panel, @NotNull Component component) {
        Rectangle bounds = boundsIn(panel, component);
        return bounds.y + bounds.height;
    }

    private static @NotNull Rectangle boundsIn(@NotNull JComponent panel, @NotNull Component component) {
        return SwingUtilities.convertRectangle(component.getParent(), component.getBounds(), panel);
    }

    private static void layOut(@NotNull Component component, @NotNull Dimension size) {
        component.setSize(size);
        layOut(component);
    }

    private static void layOut(@NotNull Component component) {
        if (component instanceof Container container) {
            container.doLayout();
            for (Component child : container.getComponents()) {
                layOut(child);
            }
        }
    }
}
