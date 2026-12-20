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
package com.redhat.devtools.lsp4ij.templates;

import com.intellij.diff.DiffDialogHints;
import com.intellij.diff.DiffManager;
import com.intellij.diff.DiffRequestPanel;
import com.intellij.diff.chains.DiffRequestChain;
import com.intellij.diff.contents.DocumentContent;
import com.intellij.diff.merge.MergeRequest;
import com.intellij.diff.merge.MergeResult;
import com.intellij.diff.merge.TextMergeRequest;
import com.intellij.diff.requests.DiffRequest;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.ServiceContainerUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.awt.Window;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.function.Function;

/**
 * The merge windows of the IDE in a test of an update of a server from its template (#2589): each window which an
 * update opens takes the next answer, as the user would give it, and the windows are kept, so that the test checks what
 * they showed. A window can also stay open until the test answers it ({@link #thenHold()}), as a merge tool of its own
 * shows it beside the IDE, while a pull loads, as a test of the servers which a project shares makes one (#2588).
 */
public final class FakeMergeWindows extends DiffManager {

    /**
     * A window which the user closed, with what the user did in it.
     *
     * @param title  the title of the window.
     * @param titles the titles of the server's side, of the base and of the template's side.
     * @param texts  the texts of the server's side, of the base and of the template's side.
     * @param result the text which the user accepted, or null if the user cancelled.
     */
    public record Shown(String title, List<String> titles, List<String> texts, @Nullable String result) {
    }

    // An answer which returns null keeps its window open, until the test answers it
    private final Deque<Function<TextMergeRequest, MergeResult>> answers = new ArrayDeque<>();
    private final List<Shown> shown = new ArrayList<>();
    private final Project project;
    private @Nullable TextMergeRequest held;

    private FakeMergeWindows(@NotNull Project project) {
        this.project = project;
    }

    /**
     * Makes the merge windows of the IDE fakes until the given disposable is disposed.
     */
    public static @NotNull FakeMergeWindows install(@NotNull Project project, @NotNull Disposable disposable) {
        var windows = new FakeMergeWindows(project);
        ServiceContainerUtil.replaceService(ApplicationManager.getApplication(), DiffManager.class, windows,
                disposable);
        return windows;
    }

    /**
     * The next window takes the given text as the result, which the user made in the middle.
     */
    public FakeMergeWindows thenResolve(@NotNull String text) {
        answers.add(request -> resolve(request, text));
        return this;
    }

    /**
     * The next window stays open until {@link #resolveHeld} answers it, as one which the user leaves open meanwhile.
     */
    public FakeMergeWindows thenHold() {
        answers.add(request -> null);
        return this;
    }

    /**
     * Takes the given text as the result of the window which stays open ({@link #thenHold()}), which the user made in
     * the middle, and closes it.
     */
    public void resolveHeld(@NotNull String text) {
        var request = held;
        if (request == null) {
            throw new AssertionError("no merge window stays open");
        }
        held = null;
        var texts = textsOf(request);
        request.applyResult(resolve(request, text));
        shown.add(new Shown(request.getTitle(), request.getContentTitles(), texts,
                request.getOutputContent().getDocument().getText()));
    }

    /**
     * Returns true if a window stays open, which {@link #resolveHeld} answers.
     */
    public boolean isHolding() {
        return held != null;
    }

    private @NotNull MergeResult resolve(@NotNull TextMergeRequest request, @NotNull String text) {
        var output = request.getOutputContent().getDocument();
        WriteCommandAction.runWriteCommandAction(project, () -> output.setText(text));
        return MergeResult.RESOLVED;
    }

    /**
     * The next window takes the side of the template, as Accept Right.
     */
    public FakeMergeWindows thenAcceptTemplate() {
        answers.add(request -> MergeResult.RIGHT);
        return this;
    }

    /**
     * The next window is cancelled.
     */
    public FakeMergeWindows thenCancel() {
        answers.add(request -> MergeResult.CANCEL);
        return this;
    }

    public List<Shown> getShown() {
        return shown;
    }

    public boolean hasAnswersLeft() {
        return !answers.isEmpty();
    }

    @Override
    public void showMerge(@Nullable Project project, @NotNull MergeRequest request) {
        var answer = answers.poll();
        if (answer == null) {
            throw new AssertionError("A merge window which the test didn't expect: " + request.getTitle());
        }
        var textRequest = (TextMergeRequest) request;
        var texts = textsOf(textRequest);
        MergeResult result = answer.apply(textRequest);
        if (result == null) {
            if (held != null) {
                throw new AssertionError("a merge window stays open already: " + held.getTitle());
            }
            held = textRequest;
            return;
        }
        request.applyResult(result);
        shown.add(new Shown(request.getTitle(), textRequest.getContentTitles(), texts,
                result == MergeResult.CANCEL ? null : textRequest.getOutputContent().getDocument().getText()));
    }

    private static @NotNull List<String> textsOf(@NotNull TextMergeRequest request) {
        return request.getContents().stream()
                .map(DocumentContent::getDocument)
                .map(Document::getText)
                .toList();
    }

    @Override
    public void showDiff(@Nullable Project project, @NotNull DiffRequest request) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void showDiff(@Nullable Project project, @NotNull DiffRequest request, @NotNull DiffDialogHints hints) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void showDiff(@Nullable Project project, @NotNull DiffRequestChain requests, @NotNull DiffDialogHints hints) {
        throw new UnsupportedOperationException();
    }

    @Override
    public @NotNull DiffRequestPanel createRequestPanel(@Nullable Project project,
                                                        @NotNull Disposable parent,
                                                        @Nullable Window window) {
        throw new UnsupportedOperationException();
    }
}
