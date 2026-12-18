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
import java.util.Map;
import java.util.Objects;

/**
 * A user-defined language server which a project shares in its folder {@code .lsp4ij/lsp/<name>/} (#2588): it serves
 * the files of that project only, and {@link ProjectLanguageServers} of the project keeps it, rather than the settings
 * of the IDE.
 * <p>
 * Its model, the files of its folder, is what it has: a change of the language server writes a new model to the folder
 * first, and then takes it ({@link #setModel}). It has no environment variables until #2588 part D lets each machine
 * keep its own.
 */
@ApiStatus.Internal
public class ProjectUserDefinedLanguageServerDefinition extends UserDefinedLanguageServerDefinition {

    private final @NotNull Project project;
    private final @NotNull Path folder;
    // Kept, as the language client of the language server may ask for its configuration once the project is closed
    private final @NotNull ProjectLanguageServerStore store;
    // Replaced as a whole, by the event dispatch thread, and read from any thread
    private volatile @NotNull ProjectLanguageServerModel model;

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
     * @param model    the new model of this language server, of its id.
     * @param replaced the command and the transport which this language server used when the write of the model
     *                 began, which it replaces by those of the model if it uses them still: an installer which set
     *                 others during the write writes them next. Null to keep those which it uses, which an installer
     *                 may have set on this machine only, rather than take those of the model, which are the ones of the
     *                 folder.
     */
    void setModel(@NotNull ProjectLanguageServerModel model, @Nullable CommandLineAndTransport replaced) {
        if (!model.id().equals(getId())) {
            throw new IllegalArgumentException("The model of '" + model.id() + "' isn't one of '" + getId() + "'");
        }
        // Under the lock which the installer takes to set the command, so that neither sees half of the other's change.
        // Its write of the folder comes later, outside of this lock (UICommandLineUpdater)
        synchronized (this) {
            this.model = model;
            setName(nameOf(model, folder));
            setUrl(model.url());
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
    private static @NotNull String nameOf(@NotNull ProjectLanguageServerModel model, @NotNull Path folder) {
        String name = model.name();
        if (name != null && !name.isBlank()) {
            return name;
        }
        Path folderName = folder.getFileName();
        return folderName != null ? folderName.toString() : model.id();
    }
}
