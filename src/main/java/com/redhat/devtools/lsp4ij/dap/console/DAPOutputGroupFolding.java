/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.dap.console;

import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.FoldRegion;
import com.intellij.openapi.editor.RangeMarker;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;

/**
 * Folds the groups of the DAP {@code output} events in the debug console, as VS Code shows the output of
 * {@code console.group()} collapsible: the lines of a group fold under its header, from the end of the header line to
 * the end of the last line of the group. A {@code startCollapsed} group is folded, and the others expanded. The fold
 * region of a group follows its output until its end, so that a folded group stays folded while its output comes.
 * <p>
 * Each session of a tree started with {@code startDebugging} has its own groups, as it has its own indentation (see
 * {@code DAPOutputGroups}). This class is used on the EDT only, once the output that a group starts or ends after is
 * in the document of the console.
 */
final class DAPOutputGroupFolding {

    private static final String PLACEHOLDER = "...";

    /**
     * A group which started and has not ended yet.
     */
    private static final class OpenGroup {

        // The end of the header line, where the fold region starts
        private final @NotNull RangeMarker headerEnd;
        // Whether the fold region is expanded: as the group started, then as the user left it
        private boolean expanded;
        private @Nullable FoldRegion region;

        private OpenGroup(@NotNull RangeMarker headerEnd, boolean expanded) {
            this.headerEnd = headerEnd;
            this.expanded = expanded;
        }
    }

    // The groups of each session which started and have not ended yet, the innermost first
    private final Map<Object, Deque<OpenGroup>> openGroups = new HashMap<>();

    /**
     * Starts a group of the given session, whose header is the last line of the document.
     *
     * @param editor    the editor of the console.
     * @param session   the session whose output the group is part of.
     * @param collapsed true if the group starts collapsed ({@code startCollapsed}), and false otherwise.
     */
    void start(@NotNull Editor editor, @NotNull Object session, boolean collapsed) {
        var document = editor.getDocument();
        int headerEnd = getLastLineEnd(document);
        var marker = document.createRangeMarker(headerEnd, headerEnd);
        openGroups.computeIfAbsent(session, key -> new ArrayDeque<>()).push(new OpenGroup(marker, !collapsed));
    }

    /**
     * Ends the innermost group of the given session, whose last line is the last line of the document, and folds it.
     * An end without a group of the session is ignored.
     *
     * @param editor  the editor of the console.
     * @param session the session whose output the group is part of.
     */
    void end(@NotNull Editor editor, @NotNull Object session) {
        var groups = openGroups.get(session);
        if (groups == null) {
            return;
        }
        // Its fold region then reaches its last line, and so do those of the groups around it, which contain it
        update(editor);
        var group = groups.pop();
        if (groups.isEmpty()) {
            openGroups.remove(session);
        }
        group.headerEnd.dispose();
    }

    /**
     * Folds the groups which have not ended yet up to the last line of the document, as the console prints their
     * output.
     *
     * @param editor the editor of the console.
     */
    void update(@NotNull Editor editor) {
        if (openGroups.isEmpty()) {
            return;
        }
        // The outer groups first: the fold region of an inner group is added inside the one of its outer group
        editor.getFoldingModel().runBatchFoldingOperation(() -> openGroups.values()
                .forEach(groups -> groups.descendingIterator().forEachRemaining(group -> fold(editor, group))));
    }

    /**
     * Forgets the groups which have not ended yet, as when the console is cleared.
     */
    void clear() {
        openGroups.values().forEach(groups -> groups.forEach(group -> group.headerEnd.dispose()));
        openGroups.clear();
    }

    /**
     * Folds the given group from the end of its header line to the end of the last line of the document, in place of
     * its fold region so far, whose expansion is kept.
     */
    private static void fold(@NotNull Editor editor, @NotNull OpenGroup group) {
        var foldingModel = editor.getFoldingModel();
        if (group.region != null) {
            if (group.region.isValid()) {
                group.expanded = group.region.isExpanded();
                foldingModel.removeFoldRegion(group.region);
            }
            group.region = null;
        }
        if (!group.headerEnd.isValid()) {
            // The console dropped the header, as a console with a cycle buffer does with its oldest lines
            return;
        }
        int start = group.headerEnd.getStartOffset();
        int end = getLastLineEnd(editor.getDocument());
        if (end <= start) {
            // The group has no line yet
            return;
        }
        var region = foldingModel.addFoldRegion(start, end, PLACEHOLDER);
        if (region != null) {
            region.setExpanded(group.expanded);
            group.region = region;
        }
    }

    /**
     * Returns the end of the last line of the given document, before its line end if it has one.
     */
    private static int getLastLineEnd(@NotNull Document document) {
        int length = document.getTextLength();
        return length > 0 && document.getCharsSequence().charAt(length - 1) == '\n' ? length - 1 : length;
    }
}
