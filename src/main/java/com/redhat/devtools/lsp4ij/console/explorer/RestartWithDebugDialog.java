/*******************************************************************************
 * Copyright (c) 2027 Red Hat Inc. and others.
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
package com.redhat.devtools.lsp4ij.console.explorer;

import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.ValidationInfo;
import com.intellij.ui.PortField;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.ui.components.JBLabel;
import com.intellij.util.ui.FormBuilder;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper;
import com.redhat.devtools.lsp4ij.ServerStatus;
import com.redhat.devtools.lsp4ij.server.JavaDebugRun;
import com.redhat.devtools.lsp4ij.settings.ProjectLanguageServerSettings;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.JComponent;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.util.EnumSet;
import java.util.Set;

/**
 * Asks for the debug port, and whether to wait for a debugger, for one start of a language server (#3077).
 */
@ApiStatus.Internal
public class RestartWithDebugDialog extends DialogWrapper {

    // The one which the Remote JVM Debug run configuration of the IDE suggests
    private static final int DEFAULT_PORT = 5005;

    private static final Set<ServerStatus> RUNNING =
            EnumSet.of(ServerStatus.starting, ServerStatus.started, ServerStatus.stopping);

    private final @NotNull LanguageServerWrapper languageServer;
    private final PortField port;
    private final JBCheckBox suspend =
            new JBCheckBox(LanguageServerBundle.message("language.server.debug.suspend"));

    /**
     * @param languageServer the language server, whose saved debug port and Suspend the dialog starts with.
     */
    public RestartWithDebugDialog(@NotNull LanguageServerWrapper languageServer) {
        super(languageServer.getProject(), false);
        this.languageServer = languageServer;
        var settings = ProjectLanguageServerSettings.getInstance(languageServer.getProject())
                .getLanguageServerSettings(languageServer.getServerDefinition().getId());
        port = new PortField(getPort(settings != null ? settings.getDebugPort() : null), 1);
        suspend.setSelected(settings != null && settings.isDebugSuspend());
        setTitle(LanguageServerBundle.message("lsp.console.debug.title",
                languageServer.getServerDefinition().getDisplayName()));
        setOKButtonText(LanguageServerBundle.message("action.lsp.console.explorer.restart.text"));
        setResizable(false);
        init();
    }

    private static int getPort(@Nullable String saved) {
        try {
            int number = saved == null ? 0 : Integer.parseInt(saved.strip());
            return number > 0 && number <= 65535 ? number : DEFAULT_PORT;
        } catch (NumberFormatException e) {
            return DEFAULT_PORT;
        }
    }

    @Override
    protected @NotNull JComponent createCenterPanel() {
        return FormBuilder.createFormBuilder()
                .addLabeledComponent(LanguageServerBundle.message("language.server.debug.port"), port)
                .addComponent(suspend)
                .addComponent(new JBLabel(LanguageServerBundle.message("lsp.console.debug.only.this.start"),
                        UIUtil.ComponentStyle.SMALL, UIUtil.FontColor.BRIGHTER))
                .getPanel();
    }

    @Override
    public @NotNull JComponent getPreferredFocusedComponent() {
        return port;
    }

    /**
     * Returns the chosen debug options.
     */
    public @NotNull JavaDebugRun.Options getOptions() {
        return new JavaDebugRun.Options(port.getNumber(), suspend.isSelected());
    }

    @Override
    protected @Nullable ValidationInfo doValidate() {
        int number = port.getNumber();
        if (isPortOfTheProcess(number)) {
            // Which ends before the new one starts
            return null;
        }
        try (var ignored = new ServerSocket(number, 1, InetAddress.getLoopbackAddress())) {
            return null;
        } catch (IOException e) {
            // As text: a number would get separators
            return new ValidationInfo(LanguageServerBundle.message("lsp.console.debug.port.taken",
                    String.valueOf(number), e.getLocalizedMessage()), port);
        }
    }

    private boolean isPortOfTheProcess(int number) {
        if (!RUNNING.contains(languageServer.getServerStatus())) {
            // The language server keeps the command of a process which ended
            return false;
        }
        // The language server knows its command only once it is connected
        var options = languageServer.getDebugOptionsOfThisRun();
        if (options != null && options.port() == number) {
            return true;
        }
        var commandLine = languageServer.getCurrentProcessCommandLine();
        return commandLine != null && commandLine.stream()
                .anyMatch(argument -> argument.startsWith("-agentlib:jdwp=") && argument.endsWith("address=" + number));
    }
}
