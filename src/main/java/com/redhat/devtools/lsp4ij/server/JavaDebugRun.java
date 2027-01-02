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
package com.redhat.devtools.lsp4ij.server;

import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * One start of a language server, while its plugin creates its connection provider and starts it, on the thread which
 * does so: {@link JavaProcessCommandBuilder}, which the plugin creates with the id of the language server only, takes
 * the debug options of this start from here, and says here that it uses them (#3077).
 */
@ApiStatus.Internal
public final class JavaDebugRun implements AutoCloseable {

    private static final ThreadLocal<JavaDebugRun> CURRENT = new ThreadLocal<>();

    private final @NotNull String languageServerId;
    private final @Nullable Options options;
    private final @NotNull Runnable onUse;
    private final @Nullable JavaDebugRun outer;
    private boolean used;

    /**
     * The debug options of a Java process.
     *
     * @param port    the port on which the process listens for a debugger.
     * @param suspend true if the process waits for a debugger before it runs.
     */
    public record Options(int port, boolean suspend) {
    }

    private JavaDebugRun(@NotNull String languageServerId, @Nullable Options options, @NotNull Runnable onUse) {
        this.languageServerId = languageServerId;
        this.options = options;
        this.onUse = onUse;
        this.outer = CURRENT.get();
    }

    /**
     * Begins the start of a language server on the current thread, which {@link #close()} ends.
     *
     * @param languageServerId the id of the language server.
     * @param options          the debug options for this start only, or null for the ones of the settings.
     * @param onUse            runs on this thread once the command of the language server takes them, as a plugin can
     *                         also create it while the process starts.
     */
    public static @NotNull JavaDebugRun begin(@NotNull String languageServerId, @Nullable Options options,
                                              @NotNull Runnable onUse) {
        var run = new JavaDebugRun(languageServerId, options, onUse);
        CURRENT.set(run);
        return run;
    }

    /**
     * Returns the debug options for the start of the given language server on the current thread, whose command takes
     * them, or null for the ones of the settings.
     */
    static @Nullable Options use(@NotNull String languageServerId) {
        var run = CURRENT.get();
        if (run == null || !run.languageServerId.equals(languageServerId)) {
            return null;
        }
        if (!run.used) {
            run.used = true;
            run.onUse.run();
        }
        return run.options;
    }

    /**
     * Returns true if the plugin built the command of the language server with {@link JavaProcessCommandBuilder}.
     */
    public boolean isUsed() {
        return used;
    }

    @Override
    public void close() {
        if (outer != null) {
            CURRENT.set(outer);
        } else {
            CURRENT.remove();
        }
    }
}
