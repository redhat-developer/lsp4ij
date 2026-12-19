/*******************************************************************************
 * Copyright (c) 2025 Red Hat Inc. and others.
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
package com.redhat.devtools.lsp4ij.dap.settings;

import com.intellij.openapi.options.ConfigurationException;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.NamedConfigurable;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.NlsContexts;
import com.redhat.devtools.lsp4ij.dap.definitions.DebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.settings.ui.DebugAdapterServerView;
import com.redhat.devtools.lsp4ij.project.ProjectUserDefinedDebugAdapterServerDefinition;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;

import javax.swing.*;
import java.util.Objects;

/**
 * UI settings to configure a given debug adapter server
 */
public class DebugAdapterServerConfigurable extends NamedConfigurable<DebugAdapterServerDefinition> implements DebugAdapterServerView.DebugAdapterServerNameProvider {

    private final DebugAdapterServerDefinition serverDefinition;
    private final @NotNull Project project;

    private DebugAdapterServerView myView;
    // The name of a debug adapter which a project shares (#2588) as the page has it: the one which it had as the page
    // was reset, or the one which the user typed, which the debug adapter doesn't take until the page is applied, as a
    // load of its folder, as by a pull, gives it the name of the folder, which the page takes then where the user
    // didn't type one. Null for another debug adapter, which takes the name as it is typed
    private @Nullable String pageName;

    public DebugAdapterServerConfigurable(@NotNull DebugAdapterServerDefinition serverDefinition,
                                          @NotNull Runnable updater,
                                          @NotNull Project project) {
        super(serverDefinition instanceof UserDefinedDebugAdapterServerDefinition, updater);
        this.project = project;
        this.serverDefinition = serverDefinition;
        this.pageName = serverDefinition instanceof ProjectUserDefinedDebugAdapterServerDefinition
                ? serverDefinition.getDisplayName()
                : null;
    }

    @Override
    public void setDisplayName(String name) {
        if (pageName != null) {
            pageName = name;
            return;
        }
        // Do nothing: the descriptor name is not editable.
        if (serverDefinition instanceof UserDefinedDebugAdapterServerDefinition userDefinedServer) {
            userDefinedServer.setName(name);
        }
    }

    @Override
    @ApiStatus.Internal
    public void takeDisplayName(@NotNull String name) {
        if (pageName != null && !pageName.equals(name)) {
            pageName = name;
            updateName();
        }
    }

    @Override
    public DebugAdapterServerDefinition getEditableObject() {
        return serverDefinition;
    }

    @Override
    public @NlsContexts.DetailedDescription String getBannerSlogan() {
        return serverDefinition.getDisplayName();
    }

    @Override
    public JComponent createOptionsPanel() {
        if (myView == null) {
            myView = new DebugAdapterServerView(serverDefinition, this, project);
        }
        return myView.getComponent();
    }

    @Override
    public @NlsContexts.ConfigurableName String getDisplayName() {
        return pageName != null ? pageName : serverDefinition.getDisplayName();
    }

    @Override
    public @Nullable Icon getIcon(boolean expanded) {
        return serverDefinition.getIcon();
    }

    @Override
    public boolean isModified() {
        // No page yet, as for a debug adapter which the list selected without showing it, has no edits
        return myView != null && myView.isModified();
    }

    @Override
    public void apply() throws ConfigurationException {
        // Nothing is saved with a transport which can't be used (#2563)
        myView.checkFields();
        myView.apply();
    }

    @Override
    public void reset() {
        if (pageName != null) {
            pageName = serverDefinition.getDisplayName();
            updateName();
        }
        myView.reset();
    }

    /**
     * Shows the command of the user-defined debug adapter in the Command field, as an installer which ran from the
     * Installer tab has set it, and leaves the other fields as they are, with the edits which aren't applied yet: a full
     * {@link #reset()} would discard them, as the installer JSON that just ran (#2570). The transport which the fields
     * show stays too, unless an installer set a command, other than the one which the page shows, which takes
     * {@code ${port}} while the fields show the standard input and output: then it is a socket on a free port, as the
     * installer made it for the debug adapter (#2563). After an Apply of the page itself, which also changes the command
     * and the transport, the page already shows them, and the standard input and output stays as it was applied.
     */
    public void resetCommandLine() {
        if (myView != null && serverDefinition instanceof UserDefinedDebugAdapterServerDefinition userDefinedServer) {
            String command = userDefinedServer.getCommandLine();
            if (!Objects.equals(myView.getCommandLine(), command)) {
                myView.setTransport(UserDefinedDebugAdapterServerDefinition.forInstalledCommand(myView.getTransport(),
                        command));
            }
            myView.setCommandLine(userDefinedServer.getCommandLine());
            myView.takeCommandLine();
        }
    }

    /**
     * Takes the changes of a debug adapter which a project shares (#2588) which a load of its folder made, as by a
     * pull, and the command and the transport which an installer set, in the fields which the page didn't edit: an
     * edit of the page wins, which its Apply writes ({@code DebugAdapterServerView#syncFolderChanges}).
     */
    void syncFolderChanges() {
        if (myView != null) {
            myView.syncFolderChanges();
        } else {
            // A page which isn't shown yet has no name typed in it: it takes the one which a load gave the debug
            // adapter of the project, as by a pull
            takeDisplayName(serverDefinition.getDisplayName());
        }
    }

    /**
     * Tells whether the page of this debug adapter of the project has edits which aren't applied, also once its folder
     * is gone ({@link DebugAdapterServerView#hasEditsOfItsFolder()}).
     */
    boolean hasEditsOfItsFolder() {
        return myView != null && myView.hasEditsOfItsFolder();
    }

    @TestOnly
    @Nullable DebugAdapterServerView getView() {
        return myView;
    }

    @Override
    public void disposeUIResources() {
        if (myView != null) Disposer.dispose(myView);
    }
}
