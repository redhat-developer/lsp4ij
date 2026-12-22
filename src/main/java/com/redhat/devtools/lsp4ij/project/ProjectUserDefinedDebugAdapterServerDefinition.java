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
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;

/**
 * A user-defined debug adapter which a project shares in its folder {@code .lsp4ij/dap/<name>/} (#2588): it debugs the
 * files of that project only, and {@link ProjectDebugAdapters} of the project keeps it, rather than the settings of
 * the IDE.
 * <p>
 * Its model, the files of its folder, is what it has: a change of the debug adapter writes a new model to the folder
 * first, and then takes it ({@link #setModel}). Its environment variables are those of this machine, which the
 * workspace of the project keeps, and never its folder ({@link ProjectServerLocalValues}, #2815), and the migration of
 * the DAP run configurations never created it.
 */
@ApiStatus.Internal
public class ProjectUserDefinedDebugAdapterServerDefinition extends UserDefinedDebugAdapterServerDefinition {

    private final @NotNull Project project;
    // Replaced by the event dispatch thread once the folder is renamed with the same id, and read from any thread
    private volatile @NotNull Path folder;
    // Kept, as a debug session may ask for it once the project is closed
    private final @NotNull ProjectDebugAdapterStore store;
    // Replaced as a whole, by the event dispatch thread, and read from any thread
    private volatile @NotNull ProjectDebugAdapterModel model;
    // The revision of the folder which the model was made from, which the registration of the debug adapter takes,
    // and which changes with the model, under the lock of the debug adapter, on the event dispatch thread; null until
    // it is registered
    private volatile @Nullable FolderRevision revision;
    // The revisions which the writes of the command of installers were made against, and replaced, since the last
    // other write, and the revision which the last of them wrote, under the lock of the debug adapter: a page of the
    // settings loaded before them, or between them, takes the folder as they wrote it
    private final @NotNull Set<FolderRevision> replacedByInstallers = new HashSet<>();
    private @Nullable FolderRevision writtenByInstallers;

    /**
     * Creates the debug adapter of the given model, which the given folder of the given project stores.
     *
     * @param project the project which shares the debug adapter.
     * @param model   the debug adapter, as its folder stores it.
     * @param folder  the folder of the debug adapter, which may not exist yet.
     */
    public ProjectUserDefinedDebugAdapterServerDefinition(@NotNull Project project,
                                                          @NotNull ProjectDebugAdapterModel model,
                                                          @NotNull Path folder) {
        super(model.id(), nameOf(model, folder), commandOf(model), languageMappingsOf(model),
                fileTypeMappingsOf(model));
        this.project = project;
        this.folder = folder;
        this.store = ProjectDebugAdapters.getInstance(project).getStore();
        this.model = model;
        setUserEnvironmentVariables(Map.of());
        setTransport(model.transport());
        takeValuesOf(model);
    }

    /**
     * Returns the project which shares this debug adapter, the only one whose files it debugs.
     *
     * @return the project of this debug adapter.
     */
    public @NotNull Project getProject() {
        return project;
    }

    /**
     * Returns the folder of this debug adapter, {@code .lsp4ij/dap/<name>/} in the project.
     *
     * @return the folder of this debug adapter.
     */
    public @NotNull Path getFolder() {
        return folder;
    }

    /**
     * Takes the given folder, which has this debug adapter now, as after its folder was renamed, which kept its id: a
     * debug adapter without a name takes the name of its new folder.
     *
     * @param folder the folder of the debug adapter.
     */
    void setFolder(@NotNull Path folder) {
        // Under the lock of setModel, whose name the folder gives
        synchronized (this) {
            this.folder = folder;
            setName(nameOf(model, folder));
        }
    }

    /**
     * Returns the store of this debug adapter, that of its project.
     *
     * @return the store of this debug adapter.
     */
    public @NotNull ProjectDebugAdapterStore getStore() {
        return store;
    }

    /**
     * Returns the model of this debug adapter, as its folder stores it.
     *
     * @return the model of this debug adapter.
     */
    public @NotNull ProjectDebugAdapterModel getModel() {
        return model;
    }

    /**
     * Returns the revision of the folder which the model of this debug adapter was made from, which a write of its
     * folder is made against, unless the page of its settings gives the one which it writes against: the write changes
     * nothing if the folder no longer has it. The page of its settings, whose form shows the model, writes against it
     * too, as the model and the revision change together, on the event dispatch thread, which the page runs on.
     *
     * @return the revision, or null if the debug adapter wasn't registered.
     */
    public @Nullable FolderRevision getRevision() {
        return revision;
    }

    /**
     * Takes the revision of the folder which the model of this debug adapter was made from, as it is registered.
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
     * Returns true if the folder of this debug adapter has its command and its transport: not while an installer's
     * write of those which it set is pending, nor once that write failed, until another write succeeds.
     *
     * @return true if the folder has the command and the transport of this debug adapter.
     */
    synchronized boolean hasStoredCommandLine() {
        // Under the lock which the installer takes to set the command, so that the model and the command go together
        return commandOf(model).equals(getCommandLine()) && model.transport().equals(getTransport());
    }

    /**
     * Returns the command and the transport which this debug adapter uses, together, under the lock which the installer
     * takes to set them, and {@link #setModel} too: a start never takes the command of one with the transport of the
     * other.
     *
     * @return the command and the transport of this debug adapter.
     */
    @Override
    public synchronized @NotNull CommandLineAndTransport getCommandLineAndTransport() {
        return super.getCommandLineAndTransport();
    }

    /**
     * Takes the values of the given model of this debug adapter, which its folder now stores.
     *
     * @param model       the new model of this debug adapter, of its id.
     * @param replaced    the command and the transport which this debug adapter used when the write of the model began,
     *                    which it replaces by those of the model if it uses them still: an installer which set others
     *                    during the write writes them next. Null to keep those which it uses, which an installer may
     *                    have set on this machine only, rather than take those of the model, which are the ones of the
     *                    folder.
     * @param revision    the revision of the folder which the model was made from, as it was written.
     * @param installedOver for a write of the command of an installer, the revision which it was made against; null
     *                      for any other write.
     */
    void setModel(@NotNull ProjectDebugAdapterModel model,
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
            if (replaced != null && replaced.equals(getCommandLineAndTransport())) {
                setCommandLine(commandOf(model));
                setTransport(model.transport());
            }
            setLanguageMappings(languageMappingsOf(model));
            setFileTypeMappings(fileTypeMappingsOf(model));
            takeValuesOf(model);
        }
    }

    private void takeValuesOf(@NotNull ProjectDebugAdapterModel model) {
        setUrl(model.url());
        setConnectTimeout(model.connectTimeout());
        setDebugServerReadyPattern(model.debugServerReadyPattern());
        setLaunchConfigurations(model.launchConfigurations());
        setAttachAddress(model.attachAddress());
        setAttachPort(model.attachPort());
        setAttachStartServer(model.attachStartServer());
        setInstallerConfiguration(model.installerConfiguration());
        setTemplateId(model.templateId());
        setTemplateBase(model.templateBase());
        setIgnoredTemplateVersion(model.ignoredTemplateVersion());
    }

    /**
     * Returns the mappings of the given model, its language mappings first, as the settings of a debug adapter of the
     * IDE store them, and as its settings page gives them.
     *
     * @param model a debug adapter, as its folder stores it.
     * @return its mappings.
     */
    static @NotNull List<ServerMappingSettings> mappingsOf(@NotNull ProjectDebugAdapterModel model) {
        return Stream.concat(languageMappingsOf(model).stream(), fileTypeMappingsOf(model).stream()).toList();
    }

    private static @NotNull List<ServerMappingSettings> languageMappingsOf(@NotNull ProjectDebugAdapterModel model) {
        return model.mappings().stream().filter(ProjectUserDefinedDebugAdapterServerDefinition::isLanguageMapping).toList();
    }

    /**
     * Returns the file type mappings and the file name pattern mappings of the given model, which a debug adapter has
     * together, as {@code DebugAdapterManager} loads those of the settings.
     */
    private static @NotNull List<ServerMappingSettings> fileTypeMappingsOf(@NotNull ProjectDebugAdapterModel model) {
        return model.mappings().stream().filter(mapping -> !isLanguageMapping(mapping)).toList();
    }

    /**
     * Returns the command of the given model, which a debug adapter without one has as an empty one.
     */
    static @NotNull String commandOf(@NotNull ProjectDebugAdapterModel model) {
        return Objects.requireNonNullElse(model.command(), "");
    }

    private static boolean isLanguageMapping(@NotNull ServerMappingSettings mapping) {
        return !StringUtils.isEmpty(mapping.getLanguage());
    }

    /**
     * Returns the name of the debug adapter of the given model, or the name of its folder, which a folder written by
     * hand without a name has.
     */
    static @NotNull String nameOf(@NotNull ProjectDebugAdapterModel model, @NotNull Path folder) {
        String name = model.name();
        if (name != null && !name.isBlank()) {
            return name;
        }
        Path folderName = folder.getFileName();
        return folderName != null ? folderName.toString() : model.id();
    }
}
