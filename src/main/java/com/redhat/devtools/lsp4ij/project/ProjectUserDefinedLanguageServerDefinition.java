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
package com.redhat.devtools.lsp4ij.project;

import com.intellij.openapi.project.Project;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * A user-defined language server which a project shares in its folder {@code .lsp4ij/lsp/<name>/} (#2588): it serves
 * the files of that project only, and {@link ProjectLanguageServers} of the project keeps it, rather than the settings
 * of the IDE.
 * <p>
 * Its model, the files of its folder, is what it has: a change of the language server writes a new model to the folder
 * first, and then takes it ({@link #setModel}). Its environment variables are those of this machine, which the
 * workspace of the project keeps, and never its folder ({@link ProjectServerLocalValues}, #2815).
 */
@ApiStatus.Internal
public class ProjectUserDefinedLanguageServerDefinition extends UserDefinedLanguageServerDefinition {

    private final @NotNull Project project;
    // Replaced by the event dispatch thread once the folder is renamed with the same id, and read from any thread
    private volatile @NotNull Path folder;
    // Kept, as the language client of the language server may ask for its configuration once the project is closed
    private final @NotNull ProjectLanguageServerStore store;
    // Replaced as a whole, by the event dispatch thread, and read from any thread
    private volatile @NotNull ProjectLanguageServerModel model;
    // The revision of the folder which the model was made from, which the registration of the language server takes,
    // and which changes with the model, under the lock of the language server, on the event dispatch thread; null until
    // it is registered
    private volatile @Nullable FolderRevision revision;
    // The revisions which the writes of the command of installers were made against, and replaced, since the last
    // other write, and the revision which the last of them wrote, under the lock of the language server: a page of the
    // settings loaded before them, or between them, takes the folder as they wrote it
    private final @NotNull Set<FolderRevision> replacedByInstallers = new HashSet<>();
    private @Nullable FolderRevision writtenByInstallers;

    /**
     * Creates the language server of the given model, which the given folder of the given project stores.
     *
     * @param project the project which shares the language server.
     * @param model   the language server, as its folder stores it.
     * @param folder  the folder of the language server, which may not exist yet.
     */
    public ProjectUserDefinedLanguageServerDefinition(@NotNull Project project,
                                                      @NotNull ProjectLanguageServerModel model,
                                                      @NotNull Path folder) {
        super(model.id(),
                model.templateId(),
                nameOf(model, folder),
                model.url(),
                "",
                model.command(),
                model.workingDir(),
                Map.of(),
                true,
                model.configuration(),
                model.expandConfiguration(),
                model.configurationSchema(),
                model.initializationOptions(),
                model.experimental(),
                model.clientConfiguration(),
                model.installerConfiguration(),
                model.workspaceFolderStrategyConfiguration());
        this.project = project;
        this.folder = folder;
        this.store = ProjectLanguageServers.getInstance(project).getStore();
        this.model = model;
        setTransport(model.transport());
        setInputs(model.inputs());
        setTemplateBase(model.templateBase());
        setIgnoredTemplateVersion(model.ignoredTemplateVersion());
        setCustomIcon(model.icon());
    }

    /**
     * Returns the project which shares this language server, the only one whose files it serves.
     *
     * @return the project of this language server.
     */
    public @NotNull Project getProject() {
        return project;
    }

    /**
     * Returns the folder of this language server, {@code .lsp4ij/lsp/<name>/} in the project.
     *
     * @return the folder of this language server.
     */
    public @NotNull Path getFolder() {
        return folder;
    }

    /**
     * Takes the given folder, which has this language server now, as after its folder was renamed, which kept its id: a
     * language server without a name takes the name of its new folder.
     *
     * @param folder the folder of the language server.
     */
    void setFolder(@NotNull Path folder) {
        // Under the lock of setModel, whose name the folder gives
        synchronized (this) {
            this.folder = folder;
            setName(nameOf(model, folder));
        }
    }

    /**
     * Returns the store of this language server, that of its project.
     *
     * @return the store of this language server.
     */
    public @NotNull ProjectLanguageServerStore getStore() {
        return store;
    }

    /**
     * Returns the model of this language server, as its folder stores it.
     *
     * @return the model of this language server.
     */
    public @NotNull ProjectLanguageServerModel getModel() {
        return model;
    }

    /**
     * Returns the revision of the folder which the model of this language server was made from, which a write of its
     * folder is made against, unless the page of its settings gives the one which it writes against: the write changes
     * nothing if the folder no longer has it. The page of its settings, whose form shows the model, writes against it
     * too, as the model and the revision change together, on the event dispatch thread, which the page runs on.
     *
     * @return the revision, or null if the language server wasn't registered.
     */
    public @Nullable FolderRevision getRevision() {
        return revision;
    }

    /**
     * Takes the revision of the folder which the model of this language server was made from, as it is registered.
     *
     * @param revision the revision.
     */
    void setRevision(@NotNull FolderRevision revision) {
        synchronized (this) {
            this.revision = revision;
            // Not one which the installers wrote
            replacedByInstallers.clear();
            writtenByInstallers = null;
        }
    }

    /**
     * Returns the revision of the folder which the writes of the command of installers wrote, if one of them was made
     * against the given one or replaced it, and no other write came after them. A page of the settings which writes
     * against the given one, as it was loaded before or between the installers which ran from its Installer tab,
     * writes against the folder as the last of them wrote it, rather than fail as if another process had changed it.
     *
     * @param revision the revision which the page writes against.
     * @return the revision which the installers wrote over it, or null.
     */
    public @Nullable FolderRevision getRevisionWrittenByInstallersOver(@NotNull FolderRevision revision) {
        synchronized (this) {
            // The revision which the last of them wrote, which another write would have replaced
            var written = this.revision;
            return written != null && written == writtenByInstallers && replacedByInstallers.contains(revision)
                    ? written
                    : null;
        }
    }

    /**
     * Returns the id of the template which this language server was made from, as its folder has it now, which a load
     * of the changes of the folder may change.
     *
     * @return the id of the template, or null.
     */
    @Override
    public @Nullable String getTemplateId() {
        return model.templateId();
    }

    /**
     * Returns true if the folder of this language server has its command and its transport: not while an installer's
     * write of those which it set is pending, nor once that write failed, until another write succeeds.
     *
     * @return true if the folder has the command and the transport of this language server.
     */
    synchronized boolean hasStoredCommandLine() {
        // Under the lock which the installer takes to set the command, so that the model and the command go together
        return Objects.equals(model.command(), getCommandLine()) && model.transport().equals(getTransport());
    }

    /**
     * Returns the command and the transport which this language server uses, together, under the lock which the
     * installer takes to set them, and {@link #setModel} too: a start never takes the command of one with the transport
     * of the other.
     *
     * @return the command and the transport of this language server.
     */
    @Override
    protected synchronized @NotNull CommandLineAndTransport getCommandLineAndTransport() {
        return super.getCommandLineAndTransport();
    }

    /**
     * Takes the values of the given model of this language server, which its folder now stores: the configurations,
     * which {@link ProjectServerConfigurations} keeps once the language server is registered, and the mappings, which
     * {@link ProjectLanguageServers} registers, aside.
     *
     * @param model       the new model of this language server, of its id.
     * @param replaced    the command and the transport which this language server used when the write of the model
     *                    began, which it replaces by those of the model if it uses them still: an installer which set
     *                    others during the write writes them next. Null to keep those which it uses, which an installer
     *                    may have set on this machine only, rather than take those of the model, which are the ones of
     *                    the folder.
     * @param revision    the revision of the folder which the model was made from, as it was written.
     * @param installedOver for a write of the command of an installer, the revision which it was made against; null
     *                      for any other write.
     */
    void setModel(@NotNull ProjectLanguageServerModel model,
                  @Nullable CommandLineAndTransport replaced,
                  @NotNull FolderRevision revision,
                  @Nullable FolderRevision installedOver) {
        if (!model.id().equals(getId())) {
            throw new IllegalArgumentException("The model of '" + model.id() + "' isn't one of '" + getId() + "'");
        }
        // Under the lock which the installer takes to set the command, so that neither sees half of the other's change.
        // Its write of the folder comes later, outside of this lock (UICommandLineUpdater)
        synchronized (this) {
            this.model = model;
            // Each revision of the writes of installers in a row, which a page loaded before or between them has
            if (installedOver == null) {
                replacedByInstallers.clear();
                writtenByInstallers = null;
            } else {
                replacedByInstallers.add(installedOver);
                if (this.revision != null) {
                    replacedByInstallers.add(this.revision);
                }
                writtenByInstallers = revision;
            }
            this.revision = revision;
            setName(nameOf(model, folder));
            setUrl(model.url());
            setCustomIcon(model.icon());
            if (replaced != null && replaced.equals(getCommandLineAndTransport())) {
                setCommandLine(model.command());
                setTransport(model.transport());
            }
            setWorkingDir(model.workingDir());
            setInputs(model.inputs());
            setClientConfigurationContent(model.clientConfiguration());
            setInstallerConfigurationContent(model.installerConfiguration());
            setWorkspaceFolderStrategyConfiguration(model.workspaceFolderStrategyConfiguration());
            setTemplateBase(model.templateBase());
            setIgnoredTemplateVersion(model.ignoredTemplateVersion());
        }
    }

    /**
     * Returns the name of the language server of the given model, or the name of its folder, which a folder written by
     * hand without a name has.
     */
    static @NotNull String nameOf(@NotNull ProjectLanguageServerModel model, @NotNull Path folder) {
        String name = model.name();
        if (name != null && !name.isBlank()) {
            return name;
        }
        Path folderName = folder.getFileName();
        return folderName != null ? folderName.toString() : model.id();
    }
}
