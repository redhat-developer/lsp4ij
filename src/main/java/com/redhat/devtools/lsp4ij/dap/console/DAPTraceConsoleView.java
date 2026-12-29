/*******************************************************************************
 * Copyright (c) 2026 Red Hat Inc. and others.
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
package com.redhat.devtools.lsp4ij.dap.console;

import com.intellij.execution.impl.EditorHyperlinkSupport;
import com.intellij.execution.ui.ConsoleViewContentType;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.project.Project;
import com.intellij.psi.search.GlobalSearchScope;
import com.redhat.devtools.lsp4ij.console.LSPConsoleViewBase;
import com.redhat.devtools.lsp4ij.console.actions.AutoFoldingAction;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * The console of the tab "DAP Trace" of a debug session, which shows the DAP messages apart from the output of the
 * program (#2923). A message with its content, as the trace level "verbose" gives it, folds under its first line.
 */
@ApiStatus.Internal
public class DAPTraceConsoleView extends LSPConsoleViewBase {

    // How the content of a message starts, on the line after its first one, as TracingMessageConsumer writes it
    private static final List<String> CONTENT_STARTS = List.of("Params: ", "Result: ", "No response returned.");

    // Only used on the EDT
    private boolean released;

    public DAPTraceConsoleView(@NotNull Project project) {
        super(project, GlobalSearchScope.allScope(project), true, false);
    }

    /**
     * Prints the trace of a DAP message.
     *
     * @param trace the trace.
     * @param error the error of the message, if it is the response of a request which failed, or null.
     */
    public void printTrace(@NotNull String trace, @Nullable String error) {
        print(endLine(trace), ConsoleViewContentType.SYSTEM_OUTPUT);
        if (error != null) {
            print(endLine(error), ConsoleViewContentType.ERROR_OUTPUT);
        }
    }

    private static @NotNull String endLine(@NotNull String text) {
        return text.endsWith("\n") ? text : text + "\n";
    }

    /**
     * Returns true once the console is disposed.
     */
    public boolean isReleased() {
        return released;
    }

    @Override
    public void dispose() {
        released = true;
        super.dispose();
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
        if (editor == null) {
            return;
        }
        editor.getFoldingModel().runBatchFoldingOperation(() -> {
            var document = editor.getDocument();
            boolean expanded = AutoFoldingAction.shouldLSPTracesBeExpanded(editor);
            // The first line of the message whose content is being read, or -1
            int traceLine = -1;
            int emptyLines = 0;
            for (int line = startLine; line <= endLine; line++) {
                var text = EditorHyperlinkSupport.getLineText(document, line, false);
                if (text.startsWith("[Trace")) {
                    // A message without content, as the level "messages" gives it, has nothing to fold: what follows it
                    // can be the error of a request which failed
                    traceLine = line < endLine && isContentStart(EditorHyperlinkSupport.getLineText(document, line + 1,
                            false)) ? line : -1;
                    emptyLines = 0;
                } else if (traceLine != -1) {
                    emptyLines = text.isEmpty() ? emptyLines + 1 : 0;
                    if (emptyLines == 2) {
                        // Two empty lines end the content
                        var region = editor.getFoldingModel().addFoldRegion(document.getLineStartOffset(traceLine),
                                document.getLineStartOffset(line),
                                EditorHyperlinkSupport.getLineText(document, traceLine, false));
                        if (region != null) {
                            region.setExpanded(expanded);
                        }
                        traceLine = -1;
                    }
                }
            }
        });
    }

    private static boolean isContentStart(@NotNull String line) {
        return CONTENT_STARTS.stream().anyMatch(line::startsWith);
    }
}
