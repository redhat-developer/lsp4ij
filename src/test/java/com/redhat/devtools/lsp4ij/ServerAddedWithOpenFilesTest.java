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
import com.intellij.psi.PsiManager;
import com.intellij.testFramework.LoggedErrorProcessor;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.UsefulTestCase;
import com.intellij.testFramework.fixtures.IdeaTestFixtureFactory;
import com.intellij.util.FileContentUtilCore;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightTestFixture;
import com.redhat.devtools.lsp4ij.fixtures.LSPTestFixtureFactory;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.concurrency.CancellablePromise;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * A language server added while many files are open, as by a plugin installed without a restart, connects each of
 * them without more read actions waiting at once than IntelliJ allows from one place (#2520), and with the PSI that
 * each has once the IDE has loaded the plugin (#2709).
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
        // The accessor of the project hears of the added language servers, and connects the open files to them. In an
        // IDE it is there once LSP4IJ has served the project, while here only the selection of an editor makes it, in
        // the background once the indexing is done, which can come after the add: the add would then go unheard, and
        // the selected file connected the way a selection connects it, which isn't what these tests check
        LanguageServiceAccessor.getInstance(fixture.getProject());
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

    public void testALanguageServerAddedAsTheIdeMakesANewPsiForAnOpenFileConnectsTheFileWithItsNewPsi() {
        CheckedTextFiles.register(getTestRootDisposable());
        var project = fixture.getProject();
        var file = fixture.addFileToProject("reparsed.txt", "content").getVirtualFile();
        FileEditorManager.getInstance(project).openFile(file, false);
        var psiBefore = ReadAction.compute(() -> PsiManager.getInstance(project).findFile(file));
        assertInstanceOf(psiBefore, CheckedTextFiles.CheckedTextFile.class);

        definition = new MockLanguageServerDefinition("added-with-reparsed-open-file", true);
        // An error logged in a read action off the EDT doesn't fail the test
        var errors = new ConcurrentLinkedQueue<String>();
        LoggedErrorProcessor.executeWith(new LoggedErrorProcessor() {
            @Override
            public @NotNull Set<Action> processError(@NotNull String category, @NotNull String message,
                                                     String @NotNull [] details, @Nullable Throwable t) {
                errors.add(message);
                return EnumSet.of(Action.LOG, Action.STDERR);
            }
        }, () -> {
            // A plugin installed without a restart adds its extensions under a write action, and the IDE then makes a
            // new PSI for the open files, as when IJ Quarkus is installed again
            WriteAction.run(() -> {
                LanguageServersRegistry.getInstance().addServerDefinition(project, definition,
                        List.of(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.txt"), null)));
                FileContentUtilCore.reparseFiles(file);
            });
            assertFalse("the PSI from before the language server was added must be invalid", psiBefore.isValid());

            var psiAfter = ReadAction.compute(() -> PsiManager.getInstance(project).findFile(file));
            var accessor = LanguageServiceAccessor.getInstance(project);
            // Once connected, the file has the features of its editor refreshed, with the PSI it was connected with
            PlatformTestUtil.waitWithEventsDispatching("the open file must be connected to the added language server, " +
                    "and its editor refreshed", () -> accessor.isConnected(file) && LSPFileSupport.hasSupport(psiAfter), 10);
        });
        assertEmpty("connecting the open file must log no error", errors);
        assertFalse("the open file must be connected with its new PSI, not with the PSI from before",
                LSPFileSupport.hasSupport(psiBefore));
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
