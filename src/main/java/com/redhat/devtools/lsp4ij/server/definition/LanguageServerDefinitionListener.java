/*******************************************************************************
 * Copyright (c) 2024 Red Hat Inc. and others.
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
package com.redhat.devtools.lsp4ij.server.definition;

import com.intellij.openapi.project.Project;
import org.jetbrains.annotations.NotNull;

import java.util.Collection;
import org.jetbrains.annotations.ApiStatus;

/**
 * Language server definition listener API.
 */
public interface LanguageServerDefinitionListener {

    abstract class LanguageServerDefinitionEvent {

        public static enum UpdatedBy {
            USER,
            INSTALLER;
        }

        private final @NotNull LanguageServerDefinitionListener.LanguageServerDefinitionEvent.@NotNull UpdatedBy updatedBy;
        protected final Project project;

        LanguageServerDefinitionEvent(@NotNull UpdatedBy updatedBy,
                                      @NotNull Project project) {
            this.updatedBy = updatedBy;
            this.project = project;
        }

        public @NotNull UpdatedBy getUpdatedBy() {
            return updatedBy;
        }

        public @NotNull Project getProject() {
            return this.project;
        }
    }

    class LanguageServerAddedEvent extends LanguageServerDefinitionEvent {

        public final Collection<LanguageServerDefinition> serverDefinitions;

        public LanguageServerAddedEvent(@NotNull Project project,
                                        @NotNull Collection<LanguageServerDefinition> serverDefinitions) {
            super(UpdatedBy.USER, project);
            this.serverDefinitions = serverDefinitions;
        }
    }

    class LanguageServerRemovedEvent extends LanguageServerDefinitionEvent {

        public final Collection<LanguageServerDefinition> serverDefinitions;

        public LanguageServerRemovedEvent(@NotNull Project project,
                                          @NotNull Collection<LanguageServerDefinition> serverDefinitions) {
            super(UpdatedBy.USER, project);
            this.serverDefinitions = serverDefinitions;
        }
    }

    class LanguageServerChangedEvent extends LanguageServerDefinitionEvent {

        public final LanguageServerDefinition serverDefinition;

        public final boolean nameChanged;
        public final boolean commandChanged;
        public final boolean workingDirChanged;
        public final boolean userEnvironmentVariablesChanged;
        public final boolean includeSystemEnvironmentVariablesChanged;
        public final boolean mappingsChanged;
        public final boolean clientConfigurationContentChanged;
        public final boolean installerConfigurationContentChanged;
        public final boolean workspaceFolderStrategyConfigurationChanged;
        // The template which the language server was created from, which settings that another IDE stored find it by,
        // as a pull of the folder of a language server of a project changes it (#2588)
        public final boolean templateIdChanged;

        public LanguageServerChangedEvent(@NotNull UpdatedBy updatedBy,
                                          @NotNull Project project,
                                          @NotNull LanguageServerDefinition serverDefinition,
                                          boolean nameChanged,
                                          boolean commandChanged,
                                          boolean workingDirChanged,
                                          boolean userEnvironmentVariablesChanged,
                                          boolean includeSystemEnvironmentVariablesChanged,
                                          boolean mappingsChanged,
                                          boolean clientConfigurationContentChanged,
                                          boolean installerConfigurationContentChanged,
                                          boolean workspaceFolderStrategyConfigurationChanged) {
            this(updatedBy, project, serverDefinition, nameChanged, commandChanged, workingDirChanged,
                    userEnvironmentVariablesChanged, includeSystemEnvironmentVariablesChanged, mappingsChanged,
                    clientConfigurationContentChanged, installerConfigurationContentChanged,
                    workspaceFolderStrategyConfigurationChanged, false);
        }

        public LanguageServerChangedEvent(@NotNull UpdatedBy updatedBy,
                                          @NotNull Project project,
                                          @NotNull LanguageServerDefinition serverDefinition,
                                          boolean nameChanged,
                                          boolean commandChanged,
                                          boolean workingDirChanged,
                                          boolean userEnvironmentVariablesChanged,
                                          boolean includeSystemEnvironmentVariablesChanged,
                                          boolean mappingsChanged,
                                          boolean clientConfigurationContentChanged,
                                          boolean installerConfigurationContentChanged,
                                          boolean workspaceFolderStrategyConfigurationChanged,
                                          boolean templateIdChanged) {
            super(updatedBy, project);
            this.serverDefinition = serverDefinition;
            this.nameChanged = nameChanged;
            this.commandChanged = commandChanged;
            this.workingDirChanged = workingDirChanged;
            this.userEnvironmentVariablesChanged = userEnvironmentVariablesChanged;
            this.includeSystemEnvironmentVariablesChanged = includeSystemEnvironmentVariablesChanged;
            this.mappingsChanged = mappingsChanged;
            this.clientConfigurationContentChanged = clientConfigurationContentChanged;
            this.installerConfigurationContentChanged = installerConfigurationContentChanged;
            this.workspaceFolderStrategyConfigurationChanged = workspaceFolderStrategyConfigurationChanged;
            this.templateIdChanged = templateIdChanged;
        }

        /**
         * Returns true if the user changed what the check or the run of the installer of the language server depends
         * on: its installer, or how it starts, with its environment. Not for a change of the installer itself, as of
         * the command which it sets.
         */
        @ApiStatus.Internal
        public boolean changesInstallation() {
            return getUpdatedBy() != UpdatedBy.INSTALLER
                    && (installerConfigurationContentChanged
                    || commandChanged
                    || workingDirChanged
                    || userEnvironmentVariablesChanged
                    || includeSystemEnvironmentVariablesChanged);
        }
    }

    void handleAdded(@NotNull LanguageServerDefinitionListener.LanguageServerAddedEvent event);

    void handleRemoved(@NotNull LanguageServerDefinitionListener.LanguageServerRemovedEvent event);

    void handleChanged(@NotNull LanguageServerDefinitionListener.LanguageServerChangedEvent event);
}
