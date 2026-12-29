/*******************************************************************************
 * Copyright (c) 2023 Red Hat Inc. and others.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v. 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0, or the Apache License, Version 2.0
 * which is available at https://www.apache.org/licenses/LICENSE-2.0.
 *
 * SPDX-License-Identifier: EPL-2.0 OR Apache-2.0
 *
 * Contributors:
 *     Red Hat Inc. - initial API and implementation
 *******************************************************************************/
package com.redhat.devtools.lsp4ij.console;

import com.intellij.execution.impl.ConsoleViewImpl;
import com.intellij.execution.impl.EditorHyperlinkSupport;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.project.Project;
import com.intellij.psi.search.GlobalSearchScope;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.console.actions.AutoFoldingAction;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import com.redhat.devtools.lsp4ij.settings.ProjectLanguageServerSettings;
import com.redhat.devtools.lsp4ij.settings.ServerTrace;
import org.jetbrains.annotations.NotNull;

import java.util.List;

/**
 * Extends {@link ConsoleViewImpl} to support custom LSP folding by using [Trace
 */
public class LSPConsoleView extends LSPConsoleViewBase {

    private final LanguageServerDefinition serverDefinition;

    public LSPConsoleView(@NotNull LanguageServerDefinition serverDefinition,
                          @NotNull Project project,
                          @NotNull GlobalSearchScope searchScope,
                          boolean viewer,
                          boolean usePredefinedMessageFilter) {
        super(project, searchScope, viewer, usePredefinedMessageFilter);
        this.serverDefinition = serverDefinition;
    }

    @Override
    protected void fillConsoleActions(List<AnAction> consoleActions) {
        consoleActions.add(new AutoFoldingAction(getEditor()));
        super.fillConsoleActions(consoleActions);
    }

    @Override
    protected void updateFoldings(int startLine, int endLine) {
        super.updateFoldings(startLine, endLine);
        if (!canApplyFolding()) {
            return;
        }

        var editor = getEditor();
        editor.getFoldingModel().runBatchFoldingOperation(() -> {
            var document = editor.getDocument();
            int foldingStartOffset = -1;
            String foldingPaceholder = null;
            int lineNumber = 0;
            boolean expanded = AutoFoldingAction.shouldLSPTracesBeExpanded(editor);
            // The line which says that the language server ended isn't part of the trace before it (#2921)
            String serverEnd = " " + LanguageServerBundle.message("lsp.console.see.errors.text") + ".";
            for (int line = startLine; line <= endLine; line++) {
                var lineText = EditorHyperlinkSupport.getLineText(document, line, false);
                boolean startsTrace = lineText.startsWith("[Trace");
                if (startsTrace || lineText.endsWith(serverEnd)) {
                    var foldingEndOffset = document.getLineStartOffset(line) - 1;
                    if (foldingStartOffset != -1 && lineNumber > 0) {
                        // Fold the previous Trace
                        var region = editor.getFoldingModel().addFoldRegion(foldingStartOffset, foldingEndOffset, foldingPaceholder);
                        if (region != null) {
                            region.setExpanded(expanded);
                        }
                    }
                    foldingStartOffset = startsTrace ? foldingEndOffset + 1 : -1;
                    foldingPaceholder = lineText;
                    lineNumber = 0;
                } else {
                    if (foldingStartOffset != -1) {
                        lineNumber++;
                    }
                }
            }
            if (foldingStartOffset != -1 && lineNumber > 0) {
                // Fold the previous end Trace
                var foldingEndOffset = document.getLineStartOffset(endLine) - 1;
                var region = editor.getFoldingModel().addFoldRegion(foldingStartOffset, foldingEndOffset, foldingPaceholder);
                if (region != null) {
                    region.setExpanded(expanded);
                }
            }
        });
    }

    /**
     * Returns true if language server settings is configured with "verbose" level trace for the language server and
     * false otherwise.
     *
     * @return true if language server settings is configured with "verbose" level trace for the language server and
     * false otherwise.
     */
    private boolean canApplyFolding() {
        ProjectLanguageServerSettings.LanguageServerDefinitionSettings settings = ProjectLanguageServerSettings.getInstance(getProject()).getLanguageServerSettings(serverDefinition.getId());
        if (settings == null) {
            return false;
        }
        return settings.getServerTrace() == ServerTrace.verbose;
    }

}
