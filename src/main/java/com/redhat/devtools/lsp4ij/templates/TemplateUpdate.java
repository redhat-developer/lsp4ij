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

import com.intellij.openapi.project.Project;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * An update of a user-defined server from the template which it was created from, which a later LSP4IJ improved
 * (#2589). A server copies the values of its template once: an update merges what the template changed since with what
 * the user changed, value by value, against the base of the server, the values which the template had when the server
 * took them (#2604). A server without a base, as one created before LSP4IJ 0.31.0, can't tell what the template
 * changed: it is offered the keys of the template which its JSON values lack, which the user takes or leaves.
 * <p>
 * The command, the working directory and the environment variables have the user's own paths, which no update
 * changes: the values are those of the base.
 */
@ApiStatus.Internal
public abstract class TemplateUpdate {

    private final @NotNull ServerTemplate template;
    private final @Nullable ServerTemplateBase base;
    private final @NotNull ServerTemplateBase templateBase;

    /**
     * Creates the update of a server from its template.
     *
     * @param template     the template which the server was created from.
     * @param base         the base of the server, or null for a server without one.
     * @param templateBase the base of the template now, which the server takes when it is updated.
     */
    protected TemplateUpdate(@NotNull ServerTemplate template,
                             @Nullable ServerTemplateBase base,
                             @NotNull ServerTemplateBase templateBase) {
        this.template = template;
        this.base = base;
        this.templateBase = templateBase;
    }

    /**
     * Returns the id of the server.
     *
     * @return the id of the server.
     */
    public abstract @NotNull String getServerId();

    /**
     * Returns the name of the server.
     *
     * @return the name of the server.
     */
    public abstract @NotNull String getServerName();

    /**
     * Returns the title of the values of the server in the merge window, as "Language server 'name'".
     *
     * @return the title of the values of the server.
     */
    public abstract @NotNull @Nls String getServerTitle();

    /**
     * Returns the title of the notification which says that the template of the server was updated.
     *
     * @return the title of the notification.
     */
    public abstract @NotNull @Nls String getNotificationTitle();

    /**
     * Returns the values of the server which its template gives it, as they are now, in the order of the tabs of its
     * settings page.
     *
     * @return the values of the server.
     */
    public abstract @NotNull List<TemplateValue> getValues();

    /**
     * Returns the version of the template which the user chose to ignore for the server.
     *
     * @return the ignored version of the template, or null.
     */
    public abstract @Nullable String getIgnoredTemplateVersion();

    /**
     * Stores the version of the template which the user chooses to ignore for the server, in its settings.
     *
     * @param version the ignored version of the template, or null to ignore none.
     */
    protected abstract void setIgnoredTemplateVersion(@Nullable String version);

    /**
     * Returns true if the server is still registered, as the user may remove it before an action of the notification.
     *
     * @return true if the server is still registered.
     */
    public abstract boolean isRegistered();

    /**
     * Saves the given values of the server through the update of its settings, which tells those who listen to it,
     * and stores the given base, with the version of the template, which the update makes the server's.
     *
     * @param project the project.
     * @param values  the values of the server, by their names, which differ from those it has.
     * @param base    the new base of the server.
     * @throws IllegalArgumentException if a value can't be saved, as mappings which the user merged into JSON which
     *                                  isn't that of mappings: nothing is then saved.
     */
    protected abstract void save(@NotNull Project project,
                                 @NotNull Map<String, String> values,
                                 @NotNull ServerTemplateBase base);

    /**
     * Returns the template which the server was created from.
     *
     * @return the template.
     */
    public @NotNull ServerTemplate getTemplate() {
        return template;
    }

    /**
     * Returns true if the server has a base, against which an update merges three-way: only such a server is offered
     * Apply.
     *
     * @return true if the server has a base.
     */
    public boolean hasBase() {
        return base != null;
    }

    /**
     * Returns the version of the template now: the release in which it last changed, or a hash of its values.
     *
     * @return the version of the template.
     */
    public @NotNull String getTemplateVersion() {
        return templateBase.getTemplateVersion();
    }

    /**
     * Returns the release in which the template changed, which the notification names: its {@code lastChanged}, or
     * null for a template without one, whose hash tells only that it changed, not in which release.
     *
     * @return the release in which the template changed, or null.
     */
    public @Nullable String getUpdatedIn() {
        String version = getTemplateVersion();
        return ServerTemplateBase.isHash(version) ? null : version;
    }

    /**
     * Returns true if the server is offered an update from its template, unless the user ignored this version of the
     * template:
     * <ul>
     *     <li>a server with a base when the template changed since the server took it (see
     *     {@link ServerTemplateBase#isOlderThan(ServerTemplateBase)});</li>
     *     <li>a server without a base, created before LSP4IJ 0.31.0, when the template's {@code lastChanged} is later
     *     than {@link ServerTemplateBase#FIRST_BASE_RELEASE}, and the template has keys which its JSON values lack.
     *     Without the release, keys which a change that its users needn't get added, as the {@code minLsp4ijVersion}
     *     of the installers of #2699, would offer it an update at each start of the IDE.</li>
     * </ul>
     *
     * @return true if the server is offered an update.
     */
    public boolean isOutdated() {
        if (getTemplateVersion().equals(getIgnoredTemplateVersion())) {
            return false;
        }
        if (base != null) {
            return base.isOlderThan(templateBase);
        }
        return ServerTemplateBase.isReleaseLaterThan(getTemplateVersion(), ServerTemplateBase.FIRST_BASE_RELEASE)
                && getValues().stream().anyMatch(value -> !value.isSameAsTemplate());
    }

    /**
     * Returns the values which the template changed and the server doesn't have, which Show changes shows.
     *
     * @return the values which the template changed.
     */
    public @NotNull List<TemplateValue> getChangedValues() {
        return getValues().stream()
                .filter(value -> value.isChangedByTemplate() && !value.isSameAsTemplate())
                .toList();
    }

    /**
     * Ignores this version of the template for the server: it isn't offered an update until the template changes
     * again.
     */
    public void ignore() {
        setIgnoredTemplateVersion(getTemplateVersion());
    }

    /**
     * Updates the server from its template: saves the given merged values, those which differ from the values of the
     * server, and makes the values and the version of the template now its base.
     *
     * @param project the project.
     * @param merged  the merged values, by their names; a value which it doesn't have keeps the server's.
     * @return true if a value of the server changed, false if it only took the new base.
     * @throws IllegalArgumentException if a value can't be saved: nothing is then saved.
     */
    public boolean update(@NotNull Project project, @NotNull Map<String, String> merged) {
        Map<String, String> changed = new LinkedHashMap<>();
        for (var value : getValues()) {
            String result = merged.get(value.name());
            if (result != null && !TemplateMerge.isSame(result, value.server(), value.json())) {
                changed.put(value.name(), TemplateMerge.normalize(result));
            }
        }
        save(project, changed, templateBase);
        setIgnoredTemplateVersion(null);
        return !changed.isEmpty();
    }
}
