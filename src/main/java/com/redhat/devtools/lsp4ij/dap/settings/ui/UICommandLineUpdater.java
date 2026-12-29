/*******************************************************************************
 * Copyright (c) 2025 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.dap.settings.ui;

import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterServerListener;
import com.redhat.devtools.lsp4ij.dap.settings.UserDefinedDebugAdapterStore;
import com.redhat.devtools.lsp4ij.installation.CommandLineUpdater;
import com.redhat.devtools.lsp4ij.installation.ServerStarter;
import com.redhat.devtools.lsp4ij.project.ProjectUserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

/**
 * UI command line updater.
 */
public class UICommandLineUpdater implements CommandLineUpdater {

    private final @NotNull UserDefinedDebugAdapterServerDefinition createdServer;

    public UICommandLineUpdater(@NotNull UserDefinedDebugAdapterServerDefinition createdServer) {
        this.createdServer = createdServer;
    }

    @Override
    public String getCommandLine() {
        return createdServer.getCommandLine();
    }

    @Override
    public @NotNull ServerStarter getServerStarter() {
        return createdServer.getServerStarter();
    }

    @Override
    public void setCommandLine(String commandLine) {
        // Under the lock of a debug adapter which a project shares (#2588), under which it reads them, so that they go
        // together; a debug adapter of the IDE is set as it always was
        TransportChange change;
        if (createdServer instanceof ProjectUserDefinedDebugAdapterServerDefinition) {
            synchronized (createdServer) {
                change = set(commandLine);
            }
        } else {
            change = set(commandLine);
        }
        if (change == null) {
            return;
        }
        UserDefinedTransport previousTransport = change.previous();
        UserDefinedTransport transport = change.current();

        // Notifications
        DebugAdapterServerListener.ChangedEvent event = new DebugAdapterServerListener.ChangedEvent(
                createdServer,
                false,
                true,
                false,
                false,
                false,
                false,
                false,
                false,
                false,
                false,
                false,
                false,
                !transport.equals(previousTransport)).byInstaller();
        DebugAdapterManager.getInstance().handleChangeEvent(event);
    }

    /**
     * Sets the given command of an installer, and the transport which it takes, in the debug adapter and in its store.
     *
     * @return the transport before and after, or null if nothing changed.
     */
    private @Nullable TransportChange set(String commandLine) {
        // A command which takes ${port} listens on it: a debug adapter which talked over its standard input and output
        // talks over a socket on that port from now on (#2563)
        UserDefinedTransport previousTransport = createdServer.getTransport();
        UserDefinedTransport transport = UserDefinedDebugAdapterServerDefinition.forInstalledCommand(previousTransport,
                commandLine);
        var store = UserDefinedDebugAdapterStore.of(createdServer);
        // The same command again changes nothing if the store has it, as the folder of a project which keeps the command
        // of the installer on this machine only, which would tell so again. The store of the IDE never has it
        if (Objects.equals(commandLine, createdServer.getCommandLine()) && transport.equals(previousTransport)
                && store.hasCommandLineOf(createdServer)) {
            return null;
        }
        createdServer.setCommandLine(commandLine);
        createdServer.setTransport(transport);

        // Update command line settings
        store.setCommandLine(createdServer, commandLine, transport);
        return new TransportChange(previousTransport, transport);
    }

    /**
     * The transport of a debug adapter before and after an installer set its command.
     */
    private record TransportChange(@NotNull UserDefinedTransport previous, @NotNull UserDefinedTransport current) {
    }
}
