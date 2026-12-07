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
package com.redhat.devtools.lsp4ij.dap.memory;

import com.intellij.xdebugger.XExpression;
import com.intellij.xdebugger.evaluation.EvaluationMode;
import com.intellij.xdebugger.frame.XValueModifier;
import com.intellij.xdebugger.impl.breakpoints.XExpressionImpl;
import org.eclipse.lsp4j.debug.MemoryEventArguments;
import org.jetbrains.annotations.NotNull;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;

import static com.redhat.devtools.lsp4ij.dap.memory.MemoryServer.BUF;
import static com.redhat.devtools.lsp4ij.dap.memory.MemoryServer.BUF_REFERENCE;
import static com.redhat.devtools.lsp4ij.dap.memory.MemoryServer.END_REFERENCE;

/**
 * LSP4IJ says that a debug adapter may give memory references and send 'memory' events, keeps the memory reference of
 * a value, and reads and writes memory with 'readMemory' and 'writeMemory' (#2112).
 */
public class DAPMemoryRequestsSessionTest extends DAPMemorySessionTestCase {

    public void testTheDebugAdapterMayGiveMemoryReferencesAndSendMemoryEvents() throws Exception {
        debug(true, true);

        var arguments = await("the initialize request", server.getInitializeArguments());

        assertEquals(Boolean.TRUE, arguments.getSupportsMemoryReferences());
        assertEquals(Boolean.TRUE, arguments.getSupportsMemoryEvent());
    }

    public void testAVariableAndAnEvaluatedExpressionKeepTheirMemoryReference() throws Exception {
        debug(true, true);

        assertEquals(BUF_REFERENCE, variable("buf").getVariable().getMemoryReference());
        assertNull(variable("len").getVariable().getMemoryReference());
        assertEquals(BUF_REFERENCE, evaluate("buf").getVariable().getMemoryReference());
    }

    public void testASetValueKeepsTheMemoryReferenceOfTheNewValue() throws Exception {
        debug(true, true);
        var buf = variable("buf");
        var modified = new CompletableFuture<Void>();

        Objects.requireNonNull(buf.getModifier()).setValue(expression("buf + 1"), new XValueModifier.XModificationCallback() {
            @Override
            public void valueModified() {
                modified.complete(null);
            }

            @Override
            public void errorOccurred(@NotNull String errorMessage) {
                modified.completeExceptionally(new AssertionError(errorMessage));
            }
        });
        await("the new value", modified);

        assertEquals(MemoryServer.reference(BUF + 1), buf.getVariable().getMemoryReference());
    }

    public void testTheCapabilitiesSayWhetherTheDebugAdapterReadsAndWritesMemory() throws Exception {
        debug(true, false);

        assertTrue(client().isSupportsReadMemoryRequest());
        assertFalse(client().isSupportsWriteMemoryRequest());
    }

    public void testReadMemoryReadsTheBytesAroundAMemoryReference() throws Exception {
        debug(true, true);

        var response = await("the bytes", client().readMemory(BUF_REFERENCE, -16, 32));

        assertEquals(MemoryServer.reference(BUF - 16), response.getAddress());
        assertEquals(List.of(BUF_REFERENCE + " -16 32"),
                server.getReads().stream().map(r -> r.getMemoryReference() + " " + r.getOffset() + " " + r.getCount()).toList());
        byte[] data = Base64.getDecoder().decode(response.getData());
        assertEquals(32, data.length);
        assertEquals(13, data[0]);
        assertEquals("Hello, world!", new String(data, 16, 13, StandardCharsets.US_ASCII));
    }

    public void testTheBytesPastTheReadableMemoryAreUnreadable() throws Exception {
        debug(true, true);

        var response = await("the bytes", client().readMemory(END_REFERENCE, -4, 16));

        assertEquals(4, Base64.getDecoder().decode(response.getData()).length);
        assertEquals(Integer.valueOf(12), response.getUnreadableBytes());
    }

    public void testWriteMemoryWritesTheBytes() throws Exception {
        debug(true, true);

        var response = await("the write", client().writeMemory(BUF_REFERENCE, 7, new byte[]{'W'}, false));

        assertEquals(Integer.valueOf(1), response.getBytesWritten());
        var write = server.getWrites().get(0);
        assertEquals(BUF_REFERENCE, write.getMemoryReference());
        assertEquals(Integer.valueOf(7), write.getOffset());
        assertEquals(Boolean.FALSE, write.getAllowPartial());
        assertEquals("Hello, World!", new String(server.get(BUF, 13), StandardCharsets.US_ASCII));
    }

    public void testAMemoryEventReachesTheListenersOfTheClient() throws Exception {
        debug(true, true);
        List<MemoryEventArguments> events = new CopyOnWriteArrayList<>();
        client().addMemoryListener(events::add, getTestRootDisposable());

        server.sendMemoryEvent(BUF_REFERENCE, 0, 16);

        await("the memory event", () -> !events.isEmpty());
        assertEquals(BUF_REFERENCE, events.get(0).getMemoryReference());
        assertEquals(0, events.get(0).getOffset());
        assertEquals(16, events.get(0).getCount());
    }

    private static @NotNull XExpression expression(@NotNull String text) {
        return new XExpressionImpl(text, null, null, EvaluationMode.EXPRESSION);
    }
}
