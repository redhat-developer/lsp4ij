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

import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Which processes below a debug adapter end with it. The trees are the ones which {@code ps} shows on macOS while LLDB
 * is attached to a program: only a debugger can change the parent of a process, so that the test can't have real ones.
 */
public class DAPAdapterProcessTreeTest {

    private static final Instant ADAPTER_START = Instant.parse("2026-12-28T12:00:00Z");

    private final List<ProcessHandle> all = new ArrayList<>();
    private final FakeProcess adapter = new FakeProcess(1, null, ADAPTER_START);

    @Test
    void theProcessesWhichTheAdapterStartedAreItsOwn() {
        var debugger = new FakeProcess(2, adapter, ADAPTER_START.plusSeconds(1));
        // Started within the same tick of the clock
        var helper = new FakeProcess(3, adapter, ADAPTER_START);
        var launched = new FakeProcess(4, debugger, ADAPTER_START.plusSeconds(2));

        var tree = DAPAdapterProcessTree.of(adapter, all.stream());

        assertFalse(tree.hasAttachedProgram());
        assertEquals(List.of(adapter, debugger, launched, helper), tree.ownProcesses());
    }

    @Test
    void aProgramWhichStartedBeforeTheAdapterIsKeptWithTheProcessWhichHoldsIt() {
        var lldb = new FakeProcess(2, adapter, ADAPTER_START.plusSeconds(1));
        var debugserver = new FakeProcess(3, lldb, ADAPTER_START.plusSeconds(2));
        var program = new FakeProcess(4, debugserver, ADAPTER_START.minus(Duration.ofHours(1)));
        // Which the program started while it is debugged
        new FakeProcess(5, program, ADAPTER_START.plusSeconds(3));
        var helper = new FakeProcess(6, lldb, ADAPTER_START.plusSeconds(2));

        var tree = DAPAdapterProcessTree.of(adapter, all.stream());

        assertTrue(tree.hasAttachedProgram());
        assertEquals(List.of(adapter, lldb, helper), tree.ownProcesses());
    }

    @Test
    void anAdapterWhichHoldsTheProgramItselfStillEnds() {
        new FakeProcess(2, adapter, ADAPTER_START.minusSeconds(1));

        var tree = DAPAdapterProcessTree.of(adapter, all.stream());

        assertTrue(tree.hasAttachedProgram());
        assertEquals(List.of(adapter), tree.ownProcesses());
    }

    @Test
    void aProcessWhoseStartIsUnknownEndsWithTheAdapter() {
        var unknown = new FakeProcess(2, adapter, null);

        var tree = DAPAdapterProcessTree.of(adapter, all.stream());

        assertFalse(tree.hasAttachedProgram());
        assertEquals(List.of(adapter, unknown), tree.ownProcesses());
    }

    /**
     * A process of a tree, of which only what {@link DAPAdapterProcessTree} reads is there.
     */
    private final class FakeProcess implements ProcessHandle, ProcessHandle.Info {

        private final long pid;
        private final FakeProcess parent;
        private final Instant start;
        private final List<FakeProcess> children = new ArrayList<>();

        FakeProcess(long pid, FakeProcess parent, Instant start) {
            this.pid = pid;
            this.parent = parent;
            this.start = start;
            all.add(this);
            if (parent != null) {
                parent.children.add(this);
            }
        }

        @Override
        public long pid() {
            return pid;
        }

        @Override
        public Optional<ProcessHandle> parent() {
            return Optional.ofNullable(parent);
        }

        @Override
        public Stream<ProcessHandle> children() {
            return children.stream().map(child -> child);
        }

        @Override
        public Stream<ProcessHandle> descendants() {
            // As the one of the JDK, which takes such a child for one of an earlier process with the same PID
            return children.stream()
                    .filter(child -> start == null || child.start == null || !child.start.isBefore(start))
                    .flatMap(child -> Stream.concat(Stream.of(child), child.descendants()));
        }

        @Override
        public Info info() {
            return this;
        }

        @Override
        public Optional<Instant> startInstant() {
            return Optional.ofNullable(start);
        }

        @Override
        public Optional<String> command() {
            return Optional.empty();
        }

        @Override
        public Optional<String> commandLine() {
            return Optional.empty();
        }

        @Override
        public Optional<String[]> arguments() {
            return Optional.empty();
        }

        @Override
        public Optional<Duration> totalCpuDuration() {
            return Optional.empty();
        }

        @Override
        public Optional<String> user() {
            return Optional.empty();
        }

        @Override
        public CompletableFuture<ProcessHandle> onExit() {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean supportsNormalTermination() {
            return false;
        }

        @Override
        public boolean destroy() {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean destroyForcibly() {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean isAlive() {
            return true;
        }

        @Override
        public int compareTo(@NotNull ProcessHandle other) {
            return Long.compare(pid, other.pid());
        }

        @Override
        public String toString() {
            return "process " + pid;
        }
    }
}
