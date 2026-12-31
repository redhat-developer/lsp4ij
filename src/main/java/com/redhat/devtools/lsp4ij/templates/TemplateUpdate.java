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
import com.redhat.devtools.lsp4ij.project.FolderRevision;
import java.util.function.Consumer;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * An update of a user-defined server from the template which it was created from, which a later LSP4IJ improved
 * (#2589). A server copies the values of its template once: an update merges what the template changed since with what
 * the user changed, value by value, against the base of the server, the values which the template had when the server
 * took them (#2604). A server without a base, as one created before LSP4IJ 0.31.0, can't tell what the template
 * changed: it is offered the keys of the template which its JSON values lack, and the installer of the template as a
 * whole if its own lacks keys, which the user takes or leaves.
 * <p>
 * The command, the working directory and the environment variables have the user's own paths, which no update
 * changes: the values are those of the base.
 * <p>
 * A server which a project shares in {@code .lsp4ij} (#2588) has its values, its base and the version which the team
 * ignores in the files of its folder: an update writes them together, in one command, and the choice to ignore a
 * version writes its {@code template.json}, which everybody who uses the project gets once it is committed. A write
 * which fails, as of a file with unsaved changes, changes nothing, and tells why ({@link NotSavedException}).
 * <p>
 * An action of an update takes the values of the server, and the revision of the folder of one which a project
 * shares, as it begins ({@link #snapshot()}): its save writes nothing over a change made since, as by a pull which
 * loaded while a merge window showed, which would otherwise put the values, or the base, of before the pull back.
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
     * Stores the version of the template which the user chooses to ignore for the server, in its settings, or in the
     * {@code template.json} of its folder for a server which a project shares.
     *
     * @param version the ignored version of the template, or null to ignore none.
     * @throws NotSavedException if the folder of a server which a project shares can't be written: nothing changes
     *                           then.
     */
    protected abstract void setIgnoredTemplateVersion(@Nullable String version);

    /**
     * Returns the base which the server has now: the one which this update was made with, unless the server took
     * another one since, as from a pull of the folder of a server which a project shares.
     *
     * @return the base of the server now, or null if it has none.
     */
    protected abstract @Nullable ServerTemplateBase getCurrentBase();

    /**
     * Returns the id of the template which the server has now: the one of the template of this update, unless the
     * server took another one since, or none, as from a pull of the folder of a server which a project shares.
     *
     * @return the id of the template of the server now, or null if it has none.
     */
    protected abstract @Nullable String getCurrentTemplateId();

    /**
     * Returns the revision of the folder which the model of a server which a project shares was made from, which the
     * write of its update is made against.
     *
     * @return the revision, or null for a server of the IDE.
     */
    protected abstract @Nullable FolderRevision getFolderRevision();

    /**
     * Returns the folder in which a project shares the server, as the user knows it, as {@code .lsp4ij/lsp/foo}: an
     * update changes the files there, which everybody who uses the project gets once they are committed.
     *
     * @return the folder of the server, or null for a server of the IDE.
     */
    public abstract @Nullable String getSharedFolder();

    /**
     * Returns true if the server is still registered, as the user may remove it before an action of the notification:
     * in its project, for a server which a project shares.
     *
     * @return true if the server is still registered.
     */
    public abstract boolean isRegistered();

    /**
     * Saves the given values of the server through the update of its settings, which tells those who listen to it,
     * stores the given base, with the version of the template, which the update makes the server's, and ignores no
     * version of the template anymore. A server which a project shares has them all in the files of its folder, which
     * are written together, in one command, against the given revision, and its listeners are told of the change once
     * they are. Its folder keeps a version which it ignores if it is a release later than the version of the new base,
     * as one which a teammate with a later LSP4IJ ignored, whose update this LSP4IJ doesn't have
     * ({@link #getIgnoredVersionAfterUpdate}).
     *
     * @param project  the project.
     * @param values   the values of the server, by their names, which differ from those it has.
     * @param base     the new base of the server.
     * @param revision the revision of the folder of a server which a project shares which the action of the update
     *                 took as it began ({@link Snapshot#revision()}): the write fails if the folder changed since, as by
     *                 a pull. Null for a server of the IDE.
     * @throws IllegalArgumentException if a value can't be saved, as mappings which the user merged into JSON which
     *                                  isn't that of mappings: nothing is then saved.
     * @throws NotSavedException        if the folder of a server which a project shares can't be written, as one of its
     *                                  files has unsaved changes, or changed since the given revision, or if the server
     *                                  was unregistered before the write: nothing is then saved, unless the write
     *                                  couldn't put back what it changed ({@link NotSavedException#isPartlyWritten()}).
     */
    protected abstract void save(@NotNull Project project,
                                 @NotNull Map<String, String> values,
                                 @NotNull ServerTemplateBase base,
                                 @Nullable FolderRevision revision);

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
     * Returns true if the server still has the template of this update. A pull of the folder of a server which a
     * project shares can give it another template, or none, while it keeps its base and stays registered: this update
     * would write the values and the base of its own template under the other one.
     *
     * @return true if the server still has the template of this update.
     */
    public boolean hasItsTemplate() {
        return Objects.equals(template.getId(), getCurrentTemplateId());
    }

    /**
     * Returns true if this update is still one of the server: the server is registered, and has the template and the
     * base which this update was made with. A pull of the folder of a server which a project shares can give it another
     * base, as the one of an update which a teammate committed, maybe with a later LSP4IJ, which this update would take
     * back to its own, or another template, or none ({@link #hasItsTemplate()}): it saves nothing then.
     *
     * @return true if the server still has the template and the base of this update.
     */
    public boolean isCurrent() {
        return isRegistered() && hasItsTemplate() && Objects.equals(base, getCurrentBase());
    }

    /**
     * Returns true if this update is still the one which the server is offered: it is still one of the server
     * ({@link #isCurrent()}), and the server is outdated still. A pull of the folder of a server which a project shares
     * can also give it a version to ignore, which the notification of this update no longer offers. The update of a
     * server which took another template is the one of that template, if it is offered one.
     *
     * @return true if the server is still offered this update.
     */
    public boolean isOffered() {
        return isCurrent() && isOutdated();
    }

    /**
     * Returns the values which the template changed and the server doesn't have, which Show changes shows.
     *
     * @return the values which the template changed.
     */
    public @NotNull List<TemplateValue> getChangedValues() {
        return snapshot().getChangedValues();
    }

    /**
     * Returns the values of the server, and the revision of the folder of one which a project shares, as they are now:
     * an action of the update takes them as it begins, and saves nothing if they changed by the time it saves.
     *
     * @return the values and the revision of the server now.
     */
    public @NotNull Snapshot snapshot() {
        return new Snapshot(getValues(), getFolderRevision());
    }

    /**
     * Returns the version of the template which a server keeps ignoring once an update gives it the given base: the
     * given ignored version if it is a release later than the release of the base, as one which a teammate with a
     * later LSP4IJ ignored, whose update this LSP4IJ doesn't have; null otherwise, as the update makes the server
     * ignore no version anymore.
     *
     * @param ignored the version which the server ignores, or null.
     * @param newBase the base which the update gives the server.
     * @return the version which the server ignores once updated, or null.
     */
    protected static @Nullable String getIgnoredVersionAfterUpdate(@Nullable String ignored,
                                                                   @NotNull ServerTemplateBase newBase) {
        String release = newBase.getTemplateVersion();
        return release != null && !release.isBlank() && !ServerTemplateBase.isHash(release)
                && ServerTemplateBase.isReleaseLaterThan(ignored, release.trim()) ? ignored : null;
    }

    /**
     * Ignores this version of the template for the server: it isn't offered an update until the template changes
     * again. For a server which a project shares, the team ignores it, as its {@code template.json} has the version.
     *
     * @throws NotSavedException if the folder of a server which a project shares can't be written: the version isn't
     *                           ignored then.
     */
    public void ignore() {
        setIgnoredTemplateVersion(getTemplateVersion());
    }

    /**
     * Updates the server from its template: saves the given merged values, those which differ from the values of the
     * server, makes the values and the version of the template now its base, and ignores no version of the template
     * anymore. The caller checked that the server has the values of the given snapshot still.
     *
     * @param project  the project.
     * @param snapshot the values and the revision of the server as the action of the update began.
     * @param merged   the merged values, by their names; a value which it doesn't have keeps the server's.
     * @return true if a value of the server changed, false if it only took the new base.
     * @throws IllegalArgumentException if a value can't be saved: nothing is then saved.
     * @throws NotSavedException        if the folder of a server which a project shares can't be written: nothing is
     *                                  then saved, unless {@link NotSavedException#isPartlyWritten()}.
     */
    public boolean update(@NotNull Project project, @NotNull Snapshot snapshot, @NotNull Map<String, String> merged) {
        Map<String, String> changed = new LinkedHashMap<>();
        for (var value : snapshot.values()) {
            String result = merged.get(value.name());
            if (result != null && !TemplateMerge.isSame(result, value.server(), value.json())) {
                changed.put(value.name(), TemplateMerge.normalize(result));
            }
        }
        save(project, changed, templateBase, snapshot.revision());
        return !changed.isEmpty();
    }

    /**
     * The values of a server, and the revision of the folder of one which a project shares, as an action of its update
     * began: its save writes nothing if they changed since, as by a pull which loaded while a merge window showed.
     *
     * @param values   the values of the server, as {@link #getValues()} gave them.
     * @param revision the revision of the folder of a server which a project shares, which the write of the update is
     *                 made against, or null for a server of the IDE.
     */
    public record Snapshot(@NotNull List<TemplateValue> values, @Nullable FolderRevision revision) {

        public Snapshot {
            values = List.copyOf(values);
        }

        /**
         * Returns the values which the template changed and the server doesn't have, which Show changes shows.
         *
         * @return the values which the template changed.
         */
        public @NotNull List<TemplateValue> getChangedValues() {
            return values.stream()
                    .filter(value -> value.isChangedByTemplate() && !value.isSameAsTemplate())
                    .toList();
        }
    }

    /**
     * Thrown when the folder of a server which a project shares can't be written, as one of its files has unsaved
     * changes, or is read-only, or changed since it was read, as by a pull which the IDE hasn't loaded yet, or when the
     * server was unregistered before the write: nothing was written, unless the write failed part of the way and
     * couldn't put back the files which it changed ({@link #isPartlyWritten()}), and the message says why, as the user
     * reads it after the name of what failed.
     */
    public static final class NotSavedException extends RuntimeException {

        private final boolean partlyWritten;
        // Runs a task once the IDE has read the folder, or null when that doesn't help
        private final transient @Nullable Consumer<Runnable> onceRefreshed;

        /**
         * Creates the failure of a write of the folder of a server which a project shares, which wrote nothing.
         *
         * @param reason why the folder wasn't written, as the user reads it.
         */
        public NotSavedException(@NotNull @Nls String reason) {
            this(reason, false);
        }

        /**
         * Creates the failure of a write of the folder of a server which a project shares.
         *
         * @param reason        why the folder wasn't written, as the user reads it, with the files which the write
         *                      couldn't put back.
         * @param partlyWritten true if the write couldn't put back files which it changed: the folder has a part of
         *                      the update, which the user checks, or reverts, before trying again.
         */
        public NotSavedException(@NotNull @Nls String reason, boolean partlyWritten) {
            this(reason, partlyWritten, null);
        }

        /**
         * Creates the failure of a write of the folder of a server which a project shares.
         *
         * @param reason        why the folder wasn't written, as the user reads it.
         * @param partlyWritten true if the write couldn't put back files which it changed.
         * @param onceRefreshed runs a task on the event dispatch thread once the IDE has read the folder, when nothing
         *                      was written only because it hadn't yet, and null otherwise.
         */
        public NotSavedException(@NotNull @Nls String reason,
                                 boolean partlyWritten,
                                 @Nullable Consumer<Runnable> onceRefreshed) {
            super(reason);
            this.partlyWritten = partlyWritten;
            this.onceRefreshed = onceRefreshed;
        }

        /**
         * Runs the given task, which writes the folder again, once the IDE has read it, if nothing was written only
         * because it hadn't yet.
         *
         * @param task the task.
         * @return true if the task will run, and false if another write would fail too.
         */
        public boolean retryOnceRefreshed(@NotNull Runnable task) {
            if (onceRefreshed == null) {
                return false;
            }
            onceRefreshed.accept(task);
            return true;
        }

        @Override
        public @NotNull @Nls String getMessage() {
            return Objects.requireNonNull(super.getMessage());
        }

        /**
         * Returns true if the write failed part of the way, and couldn't put back the files which it changed, which the
         * message names: the folder has a part of the update.
         *
         * @return true if the folder was partly written.
         */
        public boolean isPartlyWritten() {
            return partlyWritten;
        }
    }
}
