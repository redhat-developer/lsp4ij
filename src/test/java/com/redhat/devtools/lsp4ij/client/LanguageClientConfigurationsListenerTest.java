/*******************************************************************************
 * Copyright (c) 2026 Red Hat Inc. and others.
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
package com.redhat.devtools.lsp4ij.client;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.LightPlatformTestCase;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.settings.GlobalLanguageServerSettings;
import com.redhat.devtools.lsp4ij.settings.LanguageServerSettings;
import com.redhat.devtools.lsp4ij.settings.LanguageServerSettingsListener.LanguageServerSettingsChangedEvent;
import org.jetbrains.annotations.NotNull;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * A language client listens to the configuration of all projects of its language server, in the store of the language
 * server (#2588), from when it knows its language server until it is disposed: a change of the configuration reaches
 * its {@link SettingsLanguageListener} then, and only then.
 */
public class LanguageClientConfigurationsListenerTest extends LightPlatformTestCase {

    private static final String SERVER_ID = "client-configurations-listener-test";

    public void testAClientListensOnceItKnowsItsLanguageServer() {
        var client = new TraceCountingClient(getProject());
        Disposer.register(getTestRootDisposable(), client);

        // A listener without its language server would fail on the event, which it can't tell is its own
        fireTraceChanged();
        assertEquals(0, client.traces.get());

        var wrapper = wrapper();
        client.setServerWrapper(wrapper);
        fireTraceChanged();
        assertEquals(1, client.traces.get());

        // Once, also if it is told its language server again
        client.setServerWrapper(wrapper);
        fireTraceChanged();
        assertEquals(2, client.traces.get());
    }

    public void testAClientDisposedBeforeItKnowsItsLanguageServerNeverListens() {
        var client = new TraceCountingClient(getProject());
        client.dispose();

        client.setServerWrapper(wrapper());
        fireTraceChanged();

        assertEquals(0, client.traces.get());
    }

    public void testADisposedClientNoLongerListens() {
        var client = new TraceCountingClient(getProject());
        client.setServerWrapper(wrapper());
        fireTraceChanged();
        assertEquals(1, client.traces.get());

        client.dispose();
        fireTraceChanged();

        assertEquals(1, client.traces.get());
    }

    /**
     * Tells the listeners of the configurations of all projects that the trace of the language server changed, which
     * the listener of a client of the language server sends to it.
     */
    private static void fireTraceChanged() {
        GlobalLanguageServerSettings.getInstance().handleChanged(new LanguageServerSettingsChangedEvent(SERVER_ID,
                new LanguageServerSettings.LanguageServerDefinitionSettings(),
                false, false, false, false, false, false, false, false, true, false));
    }

    private @NotNull LanguageServerWrapper wrapper() {
        var wrapper = new LanguageServerWrapper(getProject(), new MockLanguageServerDefinition(SERVER_ID, true));
        Disposer.register(getTestRootDisposable(), wrapper);
        return wrapper;
    }

    /**
     * A client which counts the changes of the trace which its listener sends it, without a language server to send
     * them to.
     */
    private static final class TraceCountingClient extends LanguageClientImpl {

        private final AtomicInteger traces = new AtomicInteger();

        private TraceCountingClient(@NotNull Project project) {
            super(project);
        }

        @Override
        public void sendServerTrace() {
            traces.incrementAndGet();
        }
    }
}
