/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.installation.definition;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * An installer whose JSON can't be read says what is wrong with it, rather than "Invalid Json object" (#2480).
 */
public class InstallerConfigurationErrorTest {

    private static final String NOT_VALID_JSON = "The installer configuration isn't valid JSON: ";

    @Test
    void anEmptyInstallerIsEmpty() {
        for (String json : List.of("", " ", "\n  \t")) {
            assertEquals("The installer configuration is empty.", error(json), "'" + json + "'");
        }
    }

    @Test
    void anInstallerWhichIsNotAnObjectIsNotAJsonObject() {
        for (String json : List.of("[]", "42", "\"installer\"", "null")) {
            assertEquals("The installer configuration isn't a JSON object.", error(json), json);
        }
    }

    @Test
    void anInstallerWhichIsNotValidJsonSaysWhere() {
        for (String json : List.of("{", "{\"name\": ", "{\"name\": \"a\"} }")) {
            String message = error(json);
            assertTrue(message.startsWith(NOT_VALID_JSON), message);
            // Gson's message, which says where, without the name of its exception
            assertTrue(message.length() > NOT_VALID_JSON.length(), message);
            assertTrue(!message.contains("Exception"), message);
        }
    }

    private static String error(String json) {
        return assertThrows(IllegalArgumentException.class, () -> new InstallerTaskRegistry().loadInstaller(json))
                .getMessage();
    }
}
