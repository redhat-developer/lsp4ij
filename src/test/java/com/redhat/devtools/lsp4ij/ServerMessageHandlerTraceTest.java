/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij;

import org.eclipse.lsp4j.LogTraceParams;
import org.junit.Test;

import java.time.LocalTime;

import static org.junit.Assert.assertEquals;

/**
 * The text that the Server Log tab of the LSP console shows for a <code>$/logTrace</code> of a language server (#2245).
 */
public class ServerMessageHandlerTraceTest {

    private static final LocalTime TIME = LocalTime.of(9, 5, 7);

    @Test
    public void aTraceShowsItsTimeAndMessage() {
        assertEquals("[Trace - 09:05:07] Computing all fixes took: 3 ms",
                ServerMessageHandler.toLogText(new LogTraceParams("Computing all fixes took: 3 ms"), TIME));
    }

    @Test
    public void aVerboseTraceShowsItsDetailsBelow() {
        assertEquals("[Trace - 09:05:07] Validating file\nfile:///a.js\n12 rules",
                ServerMessageHandler.toLogText(new LogTraceParams("Validating file", "file:///a.js\n12 rules"), TIME));
    }

    @Test
    public void emptyDetailsShowNoLine() {
        assertEquals("[Trace - 09:05:07] Validating file",
                ServerMessageHandler.toLogText(new LogTraceParams("Validating file", ""), TIME));
    }
}
