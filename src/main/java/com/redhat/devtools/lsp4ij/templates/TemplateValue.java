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

import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * A value of a user-defined server which its template gives it, which an update from the template merges (#2589): the
 * server's value, the value of its base, which the template had when the server took it, and the value of the template
 * now. Each is a text, the empty text for a value which a side doesn't have, as a debug configuration which the
 * template added.
 *
 * @param name     the name of the value, as {@link ServerTemplateBase} hashes it, as {@code configuration}.
 * @param title    the name of the value, as the merge window titles it.
 * @param json     true for a JSON value, which is merged key by key, false for one which is merged whole.
 * @param steps    true for an installer, whose JSON is a tree of steps, of which only the first of each
 *                 {@code onSuccess} and {@code onFail} runs.
 * @param server   the value of the server.
 * @param base     the value of the base, or null for a server without a base, as one created before LSP4IJ 0.31.0.
 * @param template the value of the template now.
 */
@ApiStatus.Internal
public record TemplateValue(@NotNull String name,
                            @NotNull @Nls String title,
                            boolean json,
                            boolean steps,
                            @NotNull String server,
                            @Nullable String base,
                            @NotNull String template) {

    /**
     * Returns true if the template changed the value since the server took its base, or, for a server without a base,
     * has keys which the server lacks.
     *
     * @return true if the template has something which the server may take.
     */
    public boolean isChangedByTemplate() {
        return !TemplateMerge.isSame(getBaseOrServer(), getTemplateOrSuggestion(), json);
    }

    /**
     * Returns true if the server has the value which the template gives it, or suggests to a server without a base.
     *
     * @return true if the server has the value of the template.
     */
    public boolean isSameAsTemplate() {
        return TemplateMerge.isSame(server, getTemplateOrSuggestion(), json);
    }

    /**
     * Merges the value of the server with the value of its template, three-way with the value of the base.
     *
     * @return the merged value, or a conflict, or the server's value for a server without a base.
     */
    public @NotNull TemplateMerge.Result merge() {
        return TemplateMerge.merge(server, getBaseOrServer(), getTemplateOrSuggestion(), json);
    }

    /**
     * Returns the value which the merge window shows as the base: that of the base, or the server's own value for a
     * server without a base, so that what the window shows on the side of the template is a change which the user may
     * take or leave.
     *
     * @return the value of the base, or the server's.
     */
    public @NotNull String getBaseOrServer() {
        return base != null ? base : server;
    }

    /**
     * Returns the value which the merge window shows on the side of the template: the template's value, or, for a
     * server without a base, which can't tell what the template changed since, a suggestion: the server's JSON with the
     * keys of the template which it lacks, and the server's own value for a value which isn't JSON. An installer which
     * lacks keys of the template's gets the whole installer of the template: the keys of its steps, added to those of
     * the server, would keep the server's commands, and add steps which never run (#2894).
     *
     * @return the value of the template, or the suggestion to a server without a base.
     */
    public @NotNull String getTemplateOrSuggestion() {
        if (base != null) {
            return template;
        }
        if (!json) {
            return server;
        }
        String suggestion = TemplateMerge.withMissingKeys(server, template);
        return steps && !TemplateMerge.isSame(suggestion, server, true) ? template : suggestion;
    }
}
