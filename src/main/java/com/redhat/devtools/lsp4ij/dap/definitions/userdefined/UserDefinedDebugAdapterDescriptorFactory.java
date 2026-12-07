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
import com.redhat.devtools.lsp4ij.dap.DebugServerWaitStrategy;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfiguration;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptor;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptorFactory;
import com.redhat.devtools.lsp4ij.installation.ServerInstaller;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.stream.Stream;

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
                // Configuration: the first launch and attach configurations of the debug adapter, as a run configuration
                // created in the dialog has them, and the defaults for a mode it has none for (#2482)
                var launchConfiguration = orDefault(findLaunchConfiguration(getLaunchConfigurations()),
                        findLaunchConfiguration(DEFAULT_LAUNCH_CONFIGURATIONS));
                dapConfiguration.setLaunchConfigurationId(launchConfiguration != null ? launchConfiguration.getId() : "");
                dapConfiguration.setLaunchConfiguration(launchConfiguration != null ? launchConfiguration.getContent() : "");
                var attachConfiguration = orDefault(findAttachConfiguration(getLaunchConfigurations()),
                        findAttachConfiguration(DEFAULT_LAUNCH_CONFIGURATIONS));
                dapConfiguration.setAttachConfigurationId(attachConfiguration != null ? attachConfiguration.getId() : "");
                dapConfiguration.setAttachConfiguration(attachConfiguration != null ? attachConfiguration.getContent() : "");

                var serverDefinition = getServerDefinition();
                // Mappings
                dapConfiguration.setServerMappings(Stream.concat(serverDefinition.getLanguageMappings().stream(),
                                serverDefinition.getFileTypeMappings().stream())
                        .toList());

                // Server
                dapConfiguration.setCommand(serverDefinition.getCommandLine());
                DebugServerWaitStrategy debugServerWaitStrategy = DebugServerWaitStrategy.TIMEOUT;
                int connectTimeout = serverDefinition.getConnectTimeout();
                if (connectTimeout > 0) {
                    dapConfiguration.setConnectTimeout(connectTimeout);
                } else {
                    String trackTrace = serverDefinition.getDebugServerReadyPattern();
                    if (StringUtils.isNotBlank(trackTrace)) {
                        debugServerWaitStrategy = DebugServerWaitStrategy.TRACE;
                        dapConfiguration.setDebugServerReadyPattern(trackTrace);
                    }
                }
                dapConfiguration.setDebugServerWaitStrategy(debugServerWaitStrategy);
                dapConfiguration.setAttachAddress(serverDefinition.getAttachAddress());
                dapConfiguration.setAttachPort(serverDefinition.getAttachPort());
                dapConfiguration.setAttachStartServer(serverDefinition.isAttachStartServer());

                // Installer, which the "Installer" tab of its debug sessions shows, as a run configuration created in
                // the dialog has it
                dapConfiguration.setInstallerConfiguration(serverDefinition.getInstallerConfiguration());
            }
            return true;
        }
        return false;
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
