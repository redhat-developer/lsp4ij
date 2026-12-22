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
package com.redhat.devtools.lsp4ij.dap.configurations.attach;

import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.LightPlatformTestCase;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;

import javax.swing.JLabel;
import java.util.List;

/**
 * The editor of a DAP attach run configuration, which a plugin gives, whose form the Kotlin UI DSL lays out (#2798),
 * labels its fields.
 */
public class DAPAttachSettingsEditorTest extends LightPlatformTestCase {

    public void testTheEditorLabelsItsFields() {
        var editor = new DAPAttachSettingsEditor<DAPAttachRunConfiguration<?>>(getProject());
        Disposer.register(getTestRootDisposable(), editor);

        var labels = UIUtil.findComponentsOfType(editor.getComponent(), JLabel.class);
        for (String text : List.of("Address:", "Port:", DAPBundle.message("dap.settings.editor.server.serverTrace.field"))) {
            var label = labels.stream()
                    .filter(candidate -> text.equals(candidate.getText()))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("No label " + text));
            assertNotNull(text + " labels its field", label.getLabelFor());
        }
    }
}
