/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc. and others.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-License-Identifier: EPL-2.0
 ******************************************************************************/
package com.redhat.devtools.lsp4ij;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.UsefulTestCase;
import com.intellij.testFramework.fixtures.IdeaTestFixtureFactory;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightTestFixture;
import com.redhat.devtools.lsp4ij.fixtures.LSPTestFixtureFactory;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.jetbrains.concurrency.CancellablePromise;

import java.util.ArrayList;
import java.util.List;

/**
 * A language server added while many files are open, as by a plugin installed without a restart, connects each of
 * them without more read actions waiting at once than IntelliJ allows from one place (#2520).
 */
public class ServerAddedWithOpenFilesTest extends UsefulTestCase {

    // More than IntelliJ allows from one place, which is 10
    private static final int OPEN_FILES = 12;

    // IntelliJ counts the read actions of each place only while more than 100 wait in all
    private static final int READ_ACTIONS_OF_OTHER_COMPONENTS = 101;

    // IntelliJ tells places apart by the first 10 frames of their stacks. The read actions of the other components come
    // from as many places, at most 11 from each, which IntelliJ allows: then none of them is reported, even when other
    // read actions of the JVM already wait, so that IntelliJ starts counting before they are all submitted
    private static final int PLACES_OF_OTHER_COMPONENTS = 10;

    private LSPCodeInsightTestFixture fixture;
    private MockLanguageServerDefinition definition;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        var projectBuilder = IdeaTestFixtureFactory.getFixtureFactory().createFixtureBuilder(getName());
        fixture = LSPTestFixtureFactory.getFixtureFactory().createCodeInsightFixture(projectBuilder.getFixture());
        fixture.setUp();
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            MockLanguageServer.INSTANCE.waitBeforeTearDown();
            if (definition != null) {
                LanguageServersRegistry.getInstance().removeServerDefinition(fixture.getProject(), definition);
            }
        } finally {
            try {
                fixture.tearDown();
            } finally {
                super.tearDown();
            }
        }
    }

    public void testALanguageServerAddedUnderAWriteActionConnectsEachOpenFile() {
        var project = fixture.getProject();
        var editors = FileEditorManager.getInstance(project);
        List<VirtualFile> files = new ArrayList<>();
        for (int i = 0; i < OPEN_FILES; i++) {
            var file = fixture.addFileToProject("open" + i + ".added", "content " + i).getVirtualFile();
            editors.openFile(file, false);
            files.add(file);
        }

        definition = new MockLanguageServerDefinition("added-with-open-files", true);
        List<CancellablePromise<Object>> readActionsOfOtherComponents = new ArrayList<>();
        // A plugin installed without a restart adds its extensions under a write action, while the read actions which
        // the other components of the IDE submitted wait for it
        WriteAction.run(() -> {
            for (int i = 0; i < READ_ACTIONS_OF_OTHER_COMPONENTS; i++) {
                readActionsOfOtherComponents.add(submitFromPlace(i % PLACES_OF_OTHER_COMPONENTS));
            }
            LanguageServersRegistry.getInstance().addServerDefinition(project, definition,
                    List.of(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.added"), null)));
        });

        PlatformTestUtil.waitWithEventsDispatching("the read actions of the other components must run",
                () -> readActionsOfOtherComponents.stream().allMatch(CancellablePromise::isDone), 10);
        var accessor = LanguageServiceAccessor.getInstance(project);
        PlatformTestUtil.waitWithEventsDispatching("each open file must be connected to the added language server",
                () -> files.stream().allMatch(accessor::isConnected), 10);
    }

    /**
     * Submits a read action of another component from the given place: the call nests as many times more, so that the
     * first 10 frames of its stack differ from those of the other places.
     *
     * @param place the place, from 0 to {@link #PLACES_OF_OTHER_COMPONENTS} - 1.
     * @return the read action.
     */
    private static CancellablePromise<Object> submitFromPlace(int place) {
        return place == 0
                ? ReadAction.nonBlocking(() -> null).submit(AppExecutorUtil.getAppExecutorService())
                : submitFromPlace(place - 1);
    }
}
