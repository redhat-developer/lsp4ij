/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.dap.client;

import com.google.gson.JsonNull;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The 'restart' attribute of a 'terminated' event asks to restart the session when it is present and not false
 * (#2108).
 */
class DAPTerminatedRestartTest {

    @Test
    void aRestartWhichIsAbsentOrFalseDoesNotRestart() {
        assertFalse(DAPClient.isRestart(null));
        assertFalse(DAPClient.isRestart(false));
        assertFalse(DAPClient.isRestart(JsonNull.INSTANCE));
        assertFalse(DAPClient.isRestart(new JsonPrimitive(false)));
    }

    @Test
    void aRestartWhichIsTrueOrAValueRestarts() {
        assertTrue(DAPClient.isRestart(true));
        assertTrue(DAPClient.isRestart(new JsonPrimitive(true)));
        assertTrue(DAPClient.isRestart(Map.of("x", 1)));
        assertTrue(DAPClient.isRestart(JsonParser.parseString("{\"x\": 1}")));
    }
}
