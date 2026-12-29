/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the Eclipse Public License v2.0
 * which accompanies this distribution, and is available at https://www.eclipse.org/legal/epl-v20.html
 * SPDX-License-Identifier: EPL-2.0
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.dap;

import org.jetbrains.annotations.NotNull;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * The processes below a debug adapter, without a program which it attached to.
 * <p>
 * On macOS, a debugger becomes the parent of the process which it attaches to: while LLDB is attached to an application
 * which the user started, the application is a child of LLDB's {@code debugserver}, and so in the process tree of the
 * debug adapter which IntelliJ kills. It isn't the debug adapter's to end. A process which started before the debug
 * adapter can't have been started by it. Neither is the process which holds such a program ended: the system kills a
 * traced program with its tracer, while {@code debugserver} detaches from it, and exits, once LLDB has ended.
 *
 * @param ownProcesses       the debug adapter and the processes below it which may be ended, the debug adapter first.
 * @param hasAttachedProgram true if a program which the debug adapter attached to is below it.
 */
record DAPAdapterProcessTree(@NotNull List<ProcessHandle> ownProcesses, boolean hasAttachedProgram) {

    static @NotNull DAPAdapterProcessTree of(@NotNull ProcessHandle adapter) {
        return of(adapter, ProcessHandle.allProcesses());
    }

    /**
     * Returns the tree of the given debug adapter.
     *
     * @param adapter      the process of the debug adapter.
     * @param allProcesses the processes of the system. {@link ProcessHandle#descendants()} leaves a process out which
     *                     started before its parent, as an attached program did, so that it has to be looked for there.
     * @return the tree.
     */
    static @NotNull DAPAdapterProcessTree of(@NotNull ProcessHandle adapter,
                                             @NotNull Stream<ProcessHandle> allProcesses) {
        List<ProcessHandle> own = new ArrayList<>();
        own.add(adapter);
        adapter.descendants().forEach(own::add);
        Instant adapterStart = adapter.info().startInstant().orElse(null);
        if (adapterStart == null) {
            return new DAPAdapterProcessTree(own, false);
        }
        Set<Long> ownPids = new HashSet<>();
        own.forEach(process -> ownPids.add(process.pid()));
        Set<Long> holders = new HashSet<>();
        allProcesses.forEach(process -> {
            Long parent = process.parent().map(ProcessHandle::pid).orElse(null);
            // The start of a process of another user is unknown
            if (parent != null && ownPids.contains(parent)
                    && process.info().startInstant().filter(start -> start.isBefore(adapterStart)).isPresent()) {
                holders.add(parent);
            }
        });
        // The debug adapter is what has to end, also when it holds the program itself
        own.removeIf(process -> process.pid() != adapter.pid() && holders.contains(process.pid()));
        return new DAPAdapterProcessTree(own, !holders.isEmpty());
    }
}
