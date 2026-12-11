/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.settings;

import com.intellij.openapi.components.State;
import com.intellij.openapi.components.StoragePathMacros;
import com.intellij.openapi.util.JDOMUtil;
import com.intellij.testFramework.LightPlatformTestCase;
import com.intellij.util.xmlb.XmlSerializer;
import com.redhat.devtools.lsp4ij.settings.ServerReferenceChoices.Kind;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * The servers which the user chose for the references of shared files which several user-defined servers match (#2587)
 * are kept in the workspace of the project, which IntelliJ keeps out of version control, and never in the shared files.
 */
public class ServerReferenceChoicesTest extends LightPlatformTestCase {

    private static final String STORED_ID = "3a2b1c0d-9e8f-4a7b-8c6d-5e4f3a2b1c0d";
    private static final String CHOSEN_ID = "4b3c2d1e-0f9a-4b8c-9d7e-6f5a4b3c2d1e";

    @Override
    protected void tearDown() throws Exception {
        try {
            ServerReferenceChoices.getInstance(getProject()).loadState(new ServerReferenceChoices.ChoicesState());
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testTheChoicesAreKeptInTheWorkspaceOfTheProject() {
        var state = ServerReferenceChoices.class.getAnnotation(State.class);

        assertNotNull(state);
        assertEquals(1, state.storages().length);
        assertEquals(StoragePathMacros.WORKSPACE_FILE, state.storages()[0].value());
    }

    public void testAChoiceIsSavedAndReadAgainForItsKindOfServer() throws Exception {
        var choices = ServerReferenceChoices.getInstance(getProject());
        var told = new AtomicInteger();
        choices.addChangeListener(told::incrementAndGet, getTestRootDisposable());

        choices.choose(Kind.DEBUG_ADAPTER, STORED_ID, CHOSEN_ID);
        choices.choose(Kind.DEBUG_ADAPTER, STORED_ID, CHOSEN_ID);

        assertEquals("told once for the same choice", 1, told.get());
        assertEquals(CHOSEN_ID, choices.getChosenId(Kind.DEBUG_ADAPTER, STORED_ID));
        assertNull("the choices of each kind of server are apart",
                choices.getChosenId(Kind.LANGUAGE_SERVER, STORED_ID));
        String saved = JDOMUtil.write(XmlSerializer.serialize(choices.getState()));
        assertTrue(saved, saved.contains("<debugAdapters>"));
        assertTrue(saved, saved.contains("storedId=\"" + STORED_ID + "\" chosenId=\"" + CHOSEN_ID + "\""));

        var loaded = new ServerReferenceChoices();
        loaded.loadState(XmlSerializer.deserialize(JDOMUtil.load(saved), ServerReferenceChoices.ChoicesState.class));
        assertEquals(CHOSEN_ID, loaded.getChosenId(Kind.DEBUG_ADAPTER, STORED_ID));
        assertNull(loaded.getChosenId(Kind.LANGUAGE_SERVER, STORED_ID));
    }
}
