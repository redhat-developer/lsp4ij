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
package com.redhat.devtools.lsp4ij.project;

import com.intellij.testFramework.PlatformTestUtil;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterServerListener;
import com.redhat.devtools.lsp4ij.installation.ServerInstallationStatus;
import com.redhat.devtools.lsp4ij.installation.ServerInstallerBase;
import org.jetbrains.annotations.NotNull;

/**
 * The question whether to install a debug adapter outside LSP4IJ, of a debug adapter of the IDE and of one which a
 * project shares, as the user changes and removes the debug adapter (#2924).
 */
public class ProjectDebugAdapterInstallQuestionTest extends ProjectDebugAdaptersTestCase {

    private InstallQuestions questions;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        questions = new InstallQuestions(getTestRootDisposable());
    }

    public void testTheQuestionOfARemovedProjectAdapterGoes() {
        var projectAdapter = registerProjectAdapter("project-asks");
        ask(projectAdapter);

        ProjectDebugAdapters.getInstance(getProject()).unregister(projectAdapter);

        assertFalse(questions.isOpen(1));
    }

    public void testTheQuestionOfARemovedAdapterOfTheIdeGoes() {
        var ideAdapter = addIdeAdapter("ide-asks", "IDE adapter");
        ask(ideAdapter);

        DebugAdapterManager.getInstance().removeDebugAdapterServer(ideAdapter);

        assertFalse(questions.isOpen(1));
    }

    public void testAChangedProjectAdapterIsCheckedAgain() {
        var projectAdapter = registerProjectAdapter("project-asks");
        ask(projectAdapter);

        change(projectAdapter);

        questions.waitForQuestion(2);
        assertFalse(questions.isOpen(1));
        assertTrue(questions.isOpen(2));
    }

    public void testAChangeAfterNotNowDoesNotAskAsNoDebugRunWaits() {
        var ideAdapter = addIdeAdapter("ide-asks", "IDE adapter");
        var installer = ask(ideAdapter);
        questions.answers.get(0).complete(false);
        assertTrue(installer.isInstallationDeclined());

        change(ideAdapter);

        questions.waitForQuestion(1);
        assertFalse(installer.isInstallationInProgress());
    }

    public void testACheckWhichSetsTheCommandItselfRunsOnce() throws Throwable {
        // The installer in background tasks, as outside the tests: a check which runs again and again would hang
        PlatformTestUtil.withSystemProperty("intellij.progress.task.ignoreHeadless", "true", () -> {
            var ideAdapter = addIdeAdapter("ide-asks", "IDE adapter");
            ideAdapter.setInstallerConfiguration("""
                    {
                      "name": "Test adapter",
                      "check": {"configureServer": {"name": "Use it", "command": "installed-adapter"}},
                      "run": {"configureServer": {"name": "Never", "command": "never"}}
                    }""");
            var installer = (ServerInstallerBase) ideAdapter.getServerInstaller();
            assertNotNull(installer);
            try {
                var installation = installer.checkInstallation();

                PlatformTestUtil.waitWithEventsDispatching("The check must end", installation::isDone, 30);
                assertEquals(ServerInstallationStatus.INSTALLED, installation.get());
                assertEquals("installed-adapter", ideAdapter.getCommandLine());
            } finally {
                // Which ends a check that still runs
                installer.reset();
            }
        });
    }

    private @NotNull ServerInstallerBase ask(@NotNull UserDefinedDebugAdapterServerDefinition definition) {
        definition.setInstallerConfiguration(InstallQuestions.INSTALLER);
        var installer = (ServerInstallerBase) definition.getServerInstaller();
        assertNotNull(installer);
        installer.checkInstallation();
        questions.waitForQuestion(1);
        assertTrue(questions.isOpen(1));
        return installer;
    }

    private static void change(@NotNull UserDefinedDebugAdapterServerDefinition definition) {
        DebugAdapterManager.getInstance().handleChangeEvent(new DebugAdapterServerListener.ChangedEvent(definition,
                false, true, false, false, false, false, false, false, false, false, false, false));
    }
}
