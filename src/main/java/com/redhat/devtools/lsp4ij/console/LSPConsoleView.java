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
import org.jetbrains.annotations.NotNull;

import java.util.List;

/**
 * Extends {@link ConsoleViewImpl} to support custom LSP folding by using [Trace
 */
public class LSPConsoleView extends LSPConsoleViewBase {

    // How the lines below a trace start, see TracingMessageConsumer
    private static final List<String> VERBOSE_CONTENTS = List.of("Params: ", "Result: ", "Error: ",
            "No response returned.");

    public LSPConsoleView(@NotNull LanguageServerDefinition serverDefinition,
                          @NotNull Project project,
                          @NotNull GlobalSearchScope searchScope,
                          boolean viewer,
                          boolean usePredefinedMessageFilter) {
        super(project, searchScope, viewer, usePredefinedMessageFilter);
    }

    @Override
    protected void fillConsoleActions(List<AnAction> consoleActions) {
        consoleActions.add(new AutoFoldingAction(getEditor()));
        super.fillConsoleActions(consoleActions);
    }

    @Override
    protected void updateFoldings(int startLine, int endLine) {
        super.updateFoldings(startLine, endLine);

        var editor = getEditor();
        editor.getFoldingModel().runBatchFoldingOperation(() -> {
            var document = editor.getDocument();
            int foldingStartOffset = -1;
            String foldingPaceholder = null;
            boolean verbose = false;
            boolean expanded = AutoFoldingAction.shouldLSPTracesBeExpanded(editor);
            // The line which says that the language server ended isn't part of the trace before it (#2921)
            String serverEnd = " " + LanguageServerBundle.message("lsp.console.see.errors.text") + ".";
            for (int line = startLine; line <= endLine; line++) {
                var lineText = EditorHyperlinkSupport.getLineText(document, line, false);
                boolean startsTrace = lineText.startsWith("[Trace");
                if (startsTrace || lineText.endsWith(serverEnd)) {
                    var foldingEndOffset = document.getLineStartOffset(line) - 1;
                    if (foldingStartOffset != -1 && verbose) {
                        // Fold the previous Trace
                        var region = editor.getFoldingModel().addFoldRegion(foldingStartOffset, foldingEndOffset, foldingPaceholder);
                        if (region != null) {
                            region.setExpanded(expanded);
                        }
                    }
                    foldingStartOffset = startsTrace ? foldingEndOffset + 1 : -1;
                    foldingPaceholder = lineText;
                    verbose = false;
                } else if (isVerboseContent(lineText)) {
                    verbose = true;
                }
            }
            if (foldingStartOffset != -1 && verbose) {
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
     * Returns true if the given line is the content of a trace, which only the level "verbose" writes: the traces tell,
     * and not the level of the language server, which can have changed since (#3073).
     */
    private static boolean isVerboseContent(@NotNull String line) {
        return VERBOSE_CONTENTS.stream().anyMatch(line::startsWith);
    }
}
