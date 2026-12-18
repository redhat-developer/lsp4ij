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
package com.redhat.devtools.lsp4ij.dap.descriptors.templates;

import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import com.redhat.devtools.lsp4ij.templates.ServerTemplate;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * A DAP (Debug Adapter Protocol) template.
 */
public class DAPTemplate extends ServerTemplate {

    public static final DAPTemplate NONE = new DAPTemplate() {
        @Override
        public String getName() {
            return "None";
        }
    };

    public static final DAPTemplate NEW_TEMPLATE = new DAPTemplate() {
        @Override
        public String getName() {
            return LanguageServerBundle.message("new.language.server.dialog.import.template.selection");
        }
    };

    public static final String LAUNCH_FILE_START_NAME = "launch.";
    public static final String ATTACH_FILE_START_NAME = "attach.";

    public static final String CONNECT_TIMEOUT_JSON_PROPERTY = "connectTimeout";
    public static final String DEBUG_SERVER_READY_PATTERN_JSON_PROPERTY = "debugServerReadyPattern";
    public static final String LAUNCH_PROPERTY = "launch";

    public static final String ATTACH_PROPERTY = "attach";
    public static final String ATTACH_ADDRESS_PROPERTY = "address";
    public static final String ATTACH_PORT_PROPERTY = "port";
    public static final String ATTACH_START_SERVER_PROPERTY = "startServer";

    private List<LaunchConfiguration> launchConfigurations;
    private int connectTimeout;
    private String debugServerReadyPattern;

    private String attachAddress;
    private String attachPort;
    private boolean attachStartServer;

    // How LSP4IJ talks to the debug adapter, if the template says it with "socket" (#2588)
    private @Nullable UserDefinedTransport transport;

    public void setConnectTimeout(int connectTimeout) {
        this.connectTimeout = connectTimeout;
    }

    public int getConnectTimeout() {
        return connectTimeout;
    }

    public void setDebugServerReadyPattern(String debugServerReadyPattern) {
        this.debugServerReadyPattern = debugServerReadyPattern;
    }

    public String getDebugServerReadyPattern() {
        return debugServerReadyPattern;
    }

    public List<LaunchConfiguration> getLaunchConfigurations() {
        return launchConfigurations;
    }

    public void setLaunchConfigurations(List<LaunchConfiguration> launchConfigurations) {
        this.launchConfigurations = launchConfigurations;
    }

    public String getAttachAddress() {
        return attachAddress;
    }

    public void setAttachAddress(String attachAddress) {
        this.attachAddress = attachAddress;
    }

    public String getAttachPort() {
        return attachPort;
    }

    public void setAttachPort(String attachPort) {
        this.attachPort = attachPort;
    }

    /**
     * Returns true if an attach starts the command of the Debug Adapter server, as a launch does (the template's
     * {@code "attach": {"startServer": true}}), instead of connecting to one which runs at the attach address and port.
     *
     * @return true if an attach starts the command of the Debug Adapter server.
     */
    public boolean isAttachStartServer() {
        return attachStartServer;
    }

    public void setAttachStartServer(boolean attachStartServer) {
        this.attachStartServer = attachStartServer;
    }

    /**
     * Returns how LSP4IJ talks to the debug adapter, as the {@code "socket"} of the template says it, which a debug
     * adapter writes as a language server does (#2588): over the standard input and output of its process, or over a
     * socket which the debug adapter listens on, on a port which is Auto without one.
     *
     * @return how LSP4IJ talks to the debug adapter, or null if the template has no {@code "socket"}: its command and
     * its ready pattern then give the transport, as for every template before.
     */
    public @Nullable UserDefinedTransport getTransport() {
        return transport;
    }

    public void setTransport(@Nullable UserDefinedTransport transport) {
        this.transport = transport;
    }

}
