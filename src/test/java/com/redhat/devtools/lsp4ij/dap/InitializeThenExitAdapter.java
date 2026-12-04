/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.dap;

import org.eclipse.lsp4j.debug.Capabilities;
import org.eclipse.lsp4j.debug.InitializeRequestArguments;
import org.eclipse.lsp4j.debug.launch.DSPLauncher;
import org.eclipse.lsp4j.debug.services.IDebugProtocolServer;

import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * A debug adapter, run in a process of its own by {@link DAPAdapterExitsAtStartTest}, which talks over its standard
 * streams, answers the 'initialize' request, and exits with 0 when it gets the 'launch' request, as a debug adapter
 * which ends with a short program: it started.
 */
public final class InitializeThenExitAdapter implements IDebugProtocolServer {

    private InitializeThenExitAdapter() {
    }

    public static void main(String[] args) {
        DSPLauncher.createServerLauncher(new InitializeThenExitAdapter(), System.in, System.out).startListening();
    }

    @Override
    public CompletableFuture<Capabilities> initialize(InitializeRequestArguments args) {
        return CompletableFuture.completedFuture(new Capabilities());
    }

    @Override
    public CompletableFuture<Void> launch(Map<String, Object> args) {
        System.exit(0);
        return CompletableFuture.completedFuture(null);
    }
}
