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
package com.redhat.devtools.lsp4ij.installation.definition;

import com.redhat.devtools.lsp4ij.internal.MinLsp4ijVersion;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Describes an installable server by declaring the installer tasks associated with it.
 * <p>
 * A server installer descriptor holds:
 * <ul>
 *     <li>a server installer {@code name},</li>
 *     <li>an {@link InstallerTaskRegistry} containing all known task implementations,</li>
 *     <li>an optional {@code check} task used to verify installation,</li>
 *     <li>an optional {@code run} task used to perform the installation or launch process.</li>
 * </ul>
 * This class is used during server installation workflows to identify and execute the appropriate tasks.
 */
public class ServerInstallerDescriptor {

    private final @NotNull String name;
    private final boolean executeOnStartServer;
    private final @NotNull InstallerTaskRegistry installerTaskRegistry;
    private final @NotNull Map<String, Object> properties;
    private @Nullable InstallerTask check;
    private @Nullable InstallerTask run;
    private @Nullable String minLsp4ijVersion;
    // Whether the start of a server reported that this installer needs a newer LSP4IJ
    private final AtomicBoolean newerLsp4ijReported = new AtomicBoolean();

    public ServerInstallerDescriptor(@NotNull String name,
                                     boolean executeOnStartServer,
                                     @NotNull InstallerTaskRegistry installerTaskRegistry) {
        this.name = name;
        this.executeOnStartServer = executeOnStartServer;
        this.properties = new HashMap<>();
        this.installerTaskRegistry = installerTaskRegistry;
    }

    public @NotNull String getName() {
        return name;
    }

    public boolean isExecuteOnStartServer() {
        return executeOnStartServer;
    }

    public @Nullable InstallerTask getCheck() {
        return check;
    }

    public @Nullable InstallerTask getRun() {
        return run;
    }

    public void setCheck(@Nullable InstallerTask check) {
        this.check = check;
    }

    public void setRun(@Nullable InstallerTask run) {
        this.run = run;
    }

    public void addProperty(@NotNull String key, @Nullable Object value) {
        properties.put(key, value);
    }

    public @NotNull Map<String, Object> getProperties() {
        return properties;
    }

    public @NotNull InstallerTaskRegistry getStepActionRegistry() {
        return installerTaskRegistry;
    }

    /**
     * Returns the minimum version of LSP4IJ that the {@code installer.json} says, {@code minLsp4ijVersion}, or null
     * when it says none (#2090).
     *
     * @return the minimum version of LSP4IJ of the installer, or null.
     */
    public @Nullable String getMinLsp4ijVersion() {
        return minLsp4ijVersion;
    }

    public void setMinLsp4ijVersion(@Nullable String minLsp4ijVersion) {
        this.minLsp4ijVersion = minLsp4ijVersion;
    }

    /**
     * Returns the message which refuses the installer when the running LSP4IJ is older than the minimum version that it
     * says, as it would misread what it doesn't know, or null otherwise, as for an installer without a minimum (#2090).
     *
     * @return the message which refuses the installer, or null.
     */
    public @Nullable String checkMinLsp4ijVersion() {
        return MinLsp4ijVersion.check(minLsp4ijVersion, "The installer \"" + name + "\"");
    }

    /**
     * Returns true the first time only, so that the start of a server reports once that its installer needs a newer
     * LSP4IJ.
     */
    boolean markNewerLsp4ijReported() {
        return newerLsp4ijReported.compareAndSet(false, true);
    }
}
