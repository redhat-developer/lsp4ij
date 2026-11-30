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
package com.redhat.devtools.lsp4ij.client;

import com.intellij.testFramework.PlatformTestUtil;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.settings.ProjectLanguageServerSettings;
import com.redhat.devtools.lsp4ij.settings.ServerTrace;

import java.util.List;

/**
 * The trace of a language server follows its Trace setting: the initialize request sends it, and
 * <code>$/setTrace</code> sends it again when it changes (#2245).
 */
public class ServerTraceTest extends LSPCodeInsightFixtureTestCase {

    private static final String SERVER_ID = "mock-server-id";

    public ServerTraceTest() {
        super("*.foo");
    }

    public void testTheInitializeRequestAsksForNoTraceByDefault() {
        MockLanguageServer.reset();
        awaitLanguageServers(myFixture.configureByText("main.foo", ""));

        assertEquals("off", MockLanguageServer.INSTANCE.getInitializeParams().getTrace());
    }

    public void testTheInitializeRequestAsksForTheTraceSetting() {
        MockLanguageServer.reset();
        setServerTrace(ServerTrace.messages);
        awaitLanguageServers(myFixture.configureByText("main.foo", ""));

        assertEquals("messages", MockLanguageServer.INSTANCE.getInitializeParams().getTrace());
    }

    public void testAChangedTraceSettingIsSentToTheRunningServerOnce() {
        MockLanguageServer.reset();
        awaitLanguageServers(myFixture.configureByText("main.foo", ""));
        var notifications = MockLanguageServer.INSTANCE.getNotifications();

        setServerTrace(ServerTrace.verbose);
        PlatformTestUtil.waitWithEventsDispatching("the language server must get $/setTrace",
                () -> notifications.contains("$/setTrace verbose"), IN_MEMORY_TIMEOUT_SECONDS);

        // The same setting again changes nothing, and the next change is sent too
        setServerTrace(ServerTrace.verbose);
        setServerTrace(ServerTrace.off);
        PlatformTestUtil.waitWithEventsDispatching("the language server must get $/setTrace",
                () -> notifications.contains("$/setTrace off"), IN_MEMORY_TIMEOUT_SECONDS);
        assertEquals(List.of("$/setTrace verbose", "$/setTrace off"),
                notifications.stream().filter(notification -> notification.startsWith("$/setTrace")).toList());
    }

    private void setServerTrace(ServerTrace serverTrace) {
        var settings = new ProjectLanguageServerSettings.LanguageServerDefinitionSettings();
        settings.setServerTrace(serverTrace);
        ProjectLanguageServerSettings.getInstance(myFixture.getProject()).updateSettings(SERVER_ID, settings);
    }
}
