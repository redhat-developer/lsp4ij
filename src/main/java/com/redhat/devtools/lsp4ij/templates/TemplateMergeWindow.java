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
package com.redhat.devtools.lsp4ij.templates;

import com.intellij.diff.DiffManager;
import com.intellij.diff.DiffRequestFactory;
import com.intellij.diff.InvalidDiffRequestException;
import com.intellij.diff.merge.MergeRequest;
import com.intellij.diff.merge.MergeResult;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.project.Project;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Shows values of an update of a user-defined server from its template in the three-way merge window of the IDE, one
 * value after the other (#2589): the server's value on the left, the template's on the right, and the base, which the
 * template had when the server took it, in the middle, where the user makes the result. A server without a base shows
 * its own value as the base, and on the right its value with the keys of the template which it lacks, or the whole
 * installer of the template, so that the window shows them as changes which the user takes or leaves.
 * <p>
 * The merged values are given once the user has accepted the result of each value, and nothing if the user cancels
 * one: an update saves all its values, or none. The window of the next value opens once the window of a value has
 * closed, whether the merge window of the IDE is modal or a merge tool of its own shows it.
 */
@ApiStatus.Internal
public final class TemplateMergeWindow {

    private static final Logger LOGGER = LoggerFactory.getLogger(TemplateMergeWindow.class);

    private TemplateMergeWindow() {
    }

    /**
     * Shows the given values of the given update in the merge window, one after the other, and gives the merged values,
     * by their names, to the given consumer once the user accepted the result of each: at once for no value, and never
     * if the user cancels one.
     *
     * @param project  the project.
     * @param update   the update of a server from its template.
     * @param values   the values to merge.
     * @param onMerged takes the merged values, by their names.
     */
    public static void show(@NotNull Project project,
                            @NotNull TemplateUpdate update,
                            @NotNull List<TemplateValue> values,
                            @NotNull Consumer<Map<String, String>> onMerged) {
        showFrom(project, update, values, 0, new LinkedHashMap<>(), onMerged);
    }

    private static void showFrom(@NotNull Project project,
                                 @NotNull TemplateUpdate update,
                                 @NotNull List<TemplateValue> values,
                                 int index,
                                 @NotNull Map<String, String> merged,
                                 @NotNull Consumer<Map<String, String>> onMerged) {
        if (index == values.size()) {
            onMerged.accept(merged);
            return;
        }
        var value = values.get(index);
        // A document of the IDE has \n as its line separators
        String base = TemplateMerge.normalize(value.getBaseOrServer());
        Document output = EditorFactory.getInstance().createDocument(base);
        MergeRequest request;
        try {
            request = DiffRequestFactory.getInstance().createMergeRequest(project,
                    TemplateComparison.getJsonFileType(),
                    output,
                    List.of(TemplateMerge.normalize(value.server()), base,
                            TemplateMerge.normalize(value.getTemplateOrSuggestion())),
                    LanguageServerBundle.message("template.update.merge.title", update.getServerName(), value.title()),
                    List.of(update.getServerTitle(), getBaseTitle(update), getTemplateTitle(update, value)),
                    result -> {
                        if (result == MergeResult.CANCEL) {
                            // Nothing is saved
                            return;
                        }
                        // The merge request has written the accepted side, or the resolved result, to the output
                        merged.put(value.name(), output.getText());
                        // Once the window of this value has closed
                        ApplicationManager.getApplication().invokeLater(
                                () -> showFrom(project, update, values, index + 1, merged, onMerged),
                                ModalityState.nonModal(), project.getDisposed());
                    });
        } catch (InvalidDiffRequestException e) {
            // The output is a new document, which is writable
            LOGGER.warn("The merge window can't show the {} of '{}'", value.name(), update.getServerName(), e);
            return;
        }
        DiffManager.getInstance().showMerge(project, request);
    }

    private static @NotNull @Nls String getBaseTitle(@NotNull TemplateUpdate update) {
        return update.hasBase()
                ? LanguageServerBundle.message("template.update.merge.base", update.getTemplate().getName(),
                update.getServerName())
                : update.getServerTitle();
    }

    private static @NotNull @Nls String getTemplateTitle(@NotNull TemplateUpdate update,
                                                          @NotNull TemplateValue value) {
        if (!update.hasBase() && !value.steps()) {
            return LanguageServerBundle.message("template.update.merge.missingKeys", update.getServerName(),
                    update.getTemplate().getName());
        }
        String version = update.getTemplateVersion();
        return ServerTemplateBase.isHash(version)
                ? LanguageServerBundle.message("template.update.merge.template", update.getTemplate().getName())
                : LanguageServerBundle.message("template.update.merge.template.release", update.getTemplate().getName(),
                version);
    }
}
