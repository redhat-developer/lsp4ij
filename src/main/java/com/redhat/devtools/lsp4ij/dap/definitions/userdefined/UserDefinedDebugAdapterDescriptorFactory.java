/*******************************************************************************
 * Copyright (c) 2025 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.dap.definitions.userdefined;

import com.intellij.execution.configurations.RunConfiguration;
import com.intellij.execution.configurations.RunConfigurationOptions;
import com.intellij.execution.runners.ExecutionEnvironment;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfiguration;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptor;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptorFactory;
import com.redhat.devtools.lsp4ij.installation.ServerInstaller;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

import static com.redhat.devtools.lsp4ij.dap.LaunchConfiguration.findAttachConfiguration;
import static com.redhat.devtools.lsp4ij.dap.LaunchConfiguration.findLaunchConfiguration;

/**
 * User defined {@link DebugAdapterDescriptorFactory}.
 */
public class UserDefinedDebugAdapterDescriptorFactory extends DebugAdapterDescriptorFactory {

    @Override
    public DebugAdapterDescriptor createDebugAdapterDescriptor(@NotNull RunConfigurationOptions options, @NotNull ExecutionEnvironment environment) {
        return new UserDefinedDebugAdapterDescriptor(options, environment, getServerDefinition());
    }

    @Override
    public boolean prepareConfiguration(@NotNull RunConfiguration configuration,
                                        @NotNull VirtualFile file,
                                        @NotNull Project project) {
        if (super.prepareConfiguration(configuration, file, project)) {
            if (configuration instanceof DAPRunConfiguration dapConfiguration) {
                // The run configuration refers to the first launch configuration of the debug adapter, of the Launch
                // debug mode which it is created in, as one created in the dialog does, and to the default one when it
                // has none (#2482), or to the first attach configuration when a launch can't work. It sets the debug
                // configuration of its debug mode only (#2559), and copies nothing else: it uses the debug adapter as
                // it is when it runs (#2556)
                LaunchConfiguration launchConfiguration;
                if (isAttachOnly()) {
                    dapConfiguration.setDebugMode(DebugMode.ATTACH);
                    launchConfiguration = findAttachConfiguration(getLaunchConfigurations());
                } else {
                    launchConfiguration = orDefault(findLaunchConfiguration(getLaunchConfigurations()),
                            findLaunchConfiguration(DEFAULT_LAUNCH_CONFIGURATIONS));
                }
                dapConfiguration.setDebugConfigurationId(
                        launchConfiguration != null ? launchConfiguration.getId() : "");
                // A setting of the run configuration, which the debug adapter only gives it a value for, until the debug
                // adapter has a transport (#2563)
                dapConfiguration.setAttachStartServer(getServerDefinition().isAttachStartServer());
            }
            return true;
        }
        return false;
    }

    /**
     * Returns true if a launch can't work: the debug adapter has no command, and only attach configurations, as the one
     * of the Godot editor, which runs already (#3021).
     */
    private boolean isAttachOnly() {
        return StringUtils.isBlank(getServerDefinition().getCommandLine())
                && findLaunchConfiguration(getLaunchConfigurations()) == null
                && findAttachConfiguration(getLaunchConfigurations()) != null;
    }

    /**
     * Returns the launch and attach configurations of the debug adapter, as its template gives them, and the defaults
     * when it has none.
     *
     * @return the launch and attach configurations of the debug adapter.
     */
    @Override
    public @NotNull List<LaunchConfiguration> getLaunchConfigurations() {
        List<LaunchConfiguration> launchConfigurations = getServerDefinition().getLaunchConfigurations();
        return launchConfigurations != null && !launchConfigurations.isEmpty()
                ? launchConfigurations
                : super.getLaunchConfigurations();
    }

    private static @Nullable LaunchConfiguration orDefault(@Nullable LaunchConfiguration configuration,
                                                           @Nullable LaunchConfiguration defaultConfiguration) {
        return configuration != null ? configuration : defaultConfiguration;
    }

    @Override
    public @NotNull UserDefinedDebugAdapterServerDefinition getServerDefinition() {
        return (UserDefinedDebugAdapterServerDefinition) super.getServerDefinition();
    }

    @Override
    public @Nullable ServerInstaller createServerInstaller() {
        return new UserDefinedDebugAdapterServerInstaller(getServerDefinition());
    }
}
