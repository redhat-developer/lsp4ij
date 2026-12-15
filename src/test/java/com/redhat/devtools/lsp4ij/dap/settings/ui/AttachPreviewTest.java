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
package com.redhat.devtools.lsp4ij.dap.settings.ui;

import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.util.ui.FormBuilder;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.internal.UiTexts;
import org.jetbrains.annotations.NotNull;

import javax.swing.*;
import java.util.List;

/**
 * The previews next to the address and the port of the Attach debug mode resolve their references to the parameters of
 * its JSON, and show them as unresolved while the JSON is invalid, as while a property is typed, instead of logging an
 * error at each typed character (#2420). A launch, whose JSON isn't the one of an attach, shows none (#2558).
 */
public class AttachPreviewTest extends BasePlatformTestCase {

    private static final String JSON = """
            {
              "host": "127.0.0.1",
              "port": 12345
            }""";

    private DebugAdapterServerPanel panel;
    private JPanel component;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        var builder = FormBuilder.createFormBuilder();
        panel = new DebugAdapterServerPanel(builder, null, DebugAdapterServerPanel.EditionMode.NEW_USER_DEFINED, getProject());
        component = builder.getPanel();
        panel.setAttachAddress("$host");
        panel.setAttachPort("$port");
        panel.setDebugMode(DebugMode.ATTACH);
    }

    public void testThePreviewsResolveTheParametersOfTheJson() {
        panel.setDapParameters(JSON);

        assertEquals(List.of("127.0.0.1", "12345"), previews());
    }

    public void testThePreviewsOfAnInvalidJsonAreUnresolved() {
        panel.setDapParameters(JSON);

        // As while the property "port" is typed on a new line, which the issue reported: no error is logged
        panel.setDapParameters(JSON.replace("\n}", ",\n  \"po\n}"));

        assertEquals(List.of("?", "?"), previews());
    }

    public void testAnAddressAndAPortWithoutReferencesShowNothingBesideThem() {
        panel.setDapParameters("{\"host\": ");
        panel.setAttachAddress("localhost");
        panel.setAttachPort("4711");

        // The value itself would only be repeated beside the field (#2560)
        assertEquals(List.of("", ""), previews());
    }

    public void testReferencesInBracesAreResolvedToo() {
        panel.setDapParameters(JSON);
        panel.setAttachAddress("${host}");
        panel.setAttachPort("${port}");

        assertEquals(List.of("127.0.0.1", "12345"), previews());
    }

    public void testTheFieldsSayWhatTheyTake() {
        var fields = UIUtil.findComponentsOfType(component, AttachFieldAndPreviewLabel.class).stream()
                .map(preview -> UIUtil.findComponentsOfType(preview, JTextField.class).get(0).getToolTipText())
                .toList();

        assertEquals(List.of(UiTexts.html(DAPBundle.message("dap.settings.editor.configuration.attach.address.tooltip")),
                UiTexts.html(DAPBundle.message("dap.settings.editor.configuration.attach.port.tooltip"))), fields);
    }

    public void testALaunchShowsNoPreviews() {
        panel.setDapParameters(JSON);

        // The fields of an attach stay, disabled, and the JSON of a launch has no address or port of an attach
        panel.setDebugMode(DebugMode.LAUNCH);
        panel.setDapParameters(JSON);

        assertEquals(List.of("", ""), previews());
    }

    public void testAJsonWhichIsNotAnObjectLeavesTheReferencesUnresolved() {
        panel.setDapParameters("[1, 2]");

        assertEquals(List.of("?", "?"), previews());
    }

    /**
     * Returns the previews of the address and the port, in this order.
     */
    private @NotNull List<String> previews() {
        return UIUtil.findComponentsOfType(component, AttachFieldAndPreviewLabel.class).stream()
                .map(preview -> UIUtil.findComponentsOfType(preview, JLabel.class).get(0).getText())
                .toList();
    }
}
