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

import com.redhat.devtools.lsp4ij.dap.DAPBundle;

import java.util.List;

import static com.redhat.devtools.lsp4ij.dap.memory.MemoryServer.BUF;
import static com.redhat.devtools.lsp4ij.dap.memory.MemoryServer.BUF_REFERENCE;
import static com.redhat.devtools.lsp4ij.dap.memory.MemoryServer.END_REFERENCE;

/**
 * Go to Address opens the Memory view of an expression or an address, which the debug adapter evaluates, in a tab of
 * its own (#2112).
 */
public class DAPMemoryGoToAddressSessionTest extends DAPMemorySessionTestCase {

    public void testAnExpressionOpensTheMemoryOfItsValue() throws Exception {
        debug(true, true);
        var editor = openView(END_REFERENCE);

        var file = await("the memory of buf", editor.goToAddressForTest("buf"));

        assertNotNull(file);
        assertEquals(BUF_REFERENCE, file.getMemoryReference());
        assertEquals("buf · " + BUF_REFERENCE, file.getName());
    }

    public void testNothingOpensWhileTheProgramRuns() throws Exception {
        debug(true, true);
        var editor = openView(END_REFERENCE);

        server.run();
        await("the view greys out", editor.getModel()::isRunning);

        // As Enter in the field, which the toolbar action's being disabled doesn't stop
        assertNull(await("nothing opens", editor.goToAddressForTest("buf")));
    }

    public void testAnAnswerWhichComesAfterTheProgramRanOpensNothing() throws Exception {
        debug(true, true);
        var editor = openView(END_REFERENCE);
        server.holdEvaluations();
        var opened = editor.goToAddressForTest("buf");
        await("buf asked for", () -> server.getHeldEvaluations() == 1);

        server.step(BUF + 7, new byte[]{'W'});
        await("the next stop", () -> !editor.getModel().isRunning() && server.getReads().size() > 1);
        server.answerEvaluation(0);

        assertNull("the memory reference of the answer may no longer be valid", await("nothing opens", opened));
    }

    public void testAnAddressOpensTheMemoryAtThatAddress() throws Exception {
        debug(true, true);
        var editor = openView(BUF_REFERENCE);
        String len = MemoryServer.reference(BUF - 0x10);

        var file = await("the memory at the address of len", editor.goToAddressForTest(" " + len + " "));

        assertNotNull(file);
        assertEquals(len, file.getMemoryReference());
        var model = openView(len).getModel();
        int row = model.getReferenceRow();
        assertEquals(List.of("00007FFEEFBFF590  0D 00 00 00 00 00 00 00  A0 F5 BF EF FE 7F 00 00  ................"),
                rows(model, row, row));
    }

    public void testAnAddressThatTheDebugAdapterDoesNotEvaluateIsItsOwnMemoryReference() throws Exception {
        debug(true, true);
        server.refuseAddressEvaluation();
        var editor = openView(BUF_REFERENCE);
        String len = MemoryServer.reference(BUF - 0x10);

        var file = await("the memory at the address of len", editor.goToAddressForTest(len));

        assertNotNull(file);
        assertEquals(len, file.getMemoryReference());
    }

    public void testAnExpressionWithoutMemorySaysWhy() throws Exception {
        debug(true, true);
        var editor = openView(BUF_REFERENCE);

        var file = await("no memory for len", editor.goToAddressForTest("len"));

        assertNull(file);
        assertEquals(DAPBundle.message("dap.memory.go.to.address.failed", "len", "No symbol \"len\" in current context."),
                editor.getStatusText());
    }
}
