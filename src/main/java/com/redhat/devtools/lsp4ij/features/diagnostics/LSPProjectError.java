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
package com.redhat.devtools.lsp4ij.features.diagnostics;

import com.intellij.analysis.problemsView.FileProblem;
import com.intellij.analysis.problemsView.ProblemsProvider;
import com.intellij.openapi.vfs.VirtualFile;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper;
import org.eclipse.lsp4j.Diagnostic;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

/**
 * An error that a language server reported for a file, in the Problems window's Project Errors, at its line and column,
 * the first line of its message as its text. It is a value of its language server, which it compares by identity:
 * equal errors of one language server for a file are one problem, and the same error of two language servers two.
 */
final class LSPProjectError implements FileProblem {

    private final @NotNull ProblemsProvider provider;
    private final @NotNull LanguageServerWrapper languageServer;
    private final @NotNull VirtualFile file;
    private final int line;
    private final int column;
    private final @NotNull String message;
    private final @Nullable String code;
    private final @NotNull String serverName;

    LSPProjectError(@NotNull ProblemsProvider provider,
                    @NotNull LanguageServerWrapper languageServer,
                    @NotNull VirtualFile file,
                    @NotNull Diagnostic diagnostic,
                    @NotNull String message,
                    @NotNull String serverName) {
        this.provider = provider;
        this.languageServer = languageServer;
        this.file = file;
        this.line = diagnostic.getRange().getStart().getLine();
        this.column = diagnostic.getRange().getStart().getCharacter();
        this.message = message;
        var code = diagnostic.getCode();
        this.code = code == null ? null : code.isLeft() ? code.getLeft() : String.valueOf(code.getRight());
        this.serverName = serverName;
    }

    @Override
    public @NotNull ProblemsProvider getProvider() {
        return provider;
    }

    @Override
    public @NotNull VirtualFile getFile() {
        return file;
    }

    @Override
    public int getLine() {
        return line;
    }

    @Override
    public int getColumn() {
        return column;
    }

    @Override
    public @NotNull String getText() {
        int end = message.indexOf('\n');
        return (end >= 0 ? message.substring(0, end) : message).strip();
    }

    @Override
    public @NotNull String getDescription() {
        return message + (code != null ? " [" + code + "]" : "") + " (" + serverName + ")";
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof LSPProjectError error
                && languageServer == error.languageServer
                && file.equals(error.file)
                && line == error.line
                && column == error.column
                && message.equals(error.message)
                && Objects.equals(code, error.code);
    }

    @Override
    public int hashCode() {
        return Objects.hash(languageServer, file, line, column, message, code);
    }

    @Override
    public String toString() {
        return file.getName() + ":" + (line + 1) + ":" + (column + 1) + ": " + getText();
    }
}
