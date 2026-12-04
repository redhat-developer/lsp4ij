/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.dap;

import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerInstaller;
import com.redhat.devtools.lsp4ij.installation.ServerInstallationStatus;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerContext;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerTask;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerManager;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * A run of the installer of a debug adapter which fails, as a download that fails, ends the installation as before:
 * the debug session starts, as a run can report a failure for a debug adapter that it installed. But the next debug
 * run, which the user starts, checks the installation again, and runs the installer again if the check fails, instead
 * of only in the next IDE session (#2498). A run which succeeds isn't checked again.
 */
public class DAPFailedInstallerRunTest extends BasePlatformTestCase {

    private static final int TIMEOUT = 30;

    // A task of the installers of the tests, which passes or fails as the test says for its name
    private static final String TASK = "testDebugAdapterInstallerTask";

    private static final String INSTALLER = """
            {
              "name": "Test debug adapter",
              "check": {"testDebugAdapterInstallerTask": {"name": "check"}},
              "run": {"testDebugAdapterInstallerTask": {"name": "run"}}
            }""";

    // The result of the tasks, by name, and the names of the tasks that ran, in order
    private final Map<String, Boolean> results = new ConcurrentHashMap<>();
    private final List<String> runs = new CopyOnWriteArrayList<>();

    private UserDefinedDebugAdapterServerInstaller installer;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        ServerInstallerManager.getInstance().registerFactory(TASK, (json, descriptor) -> {
            String name = json.get("name").getAsString();
            return new InstallerTask(null, name, null, null, descriptor) {
                @Override
                public boolean run(@NotNull InstallerContext context) {
                    runs.add(name);
                    return results.getOrDefault(name, false);
                }
            };
        });
        var debugAdapter = new UserDefinedDebugAdapterServerDefinition(UUID.randomUUID().toString(),
                "Test debug adapter",
                "test-debug-adapter",
                List.of(),
                List.of());
        debugAdapter.setInstallerConfiguration(INSTALLER);
        installer = new UserDefinedDebugAdapterServerInstaller(debugAdapter);
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            ServerInstallerManager.getInstance().unregisterFactory(TASK);
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testTheNextDebugRunInstallsAgainAfterAFailedRun() throws Exception {
        results.put("run", false);
        // As before: the installation ends, and the debug session starts
        assertEquals(ServerInstallationStatus.INSTALLED, debugRun());
        assertEquals(List.of("check", "run"), runs);

        results.put("run", true);
        assertEquals(ServerInstallationStatus.INSTALLED, debugRun());
        assertEquals("The next debug run must check and run the installer again",
                List.of("check", "run", "check", "run"), runs);

        // The run succeeded: the debug runs after it don't check again
        assertEquals(ServerInstallationStatus.INSTALLED, debugRun());
        assertEquals(List.of("check", "run", "check", "run"), runs);
    }

    public void testEachDebugRunInstallsAgainWhileTheRunFails() throws Exception {
        results.put("run", false);

        assertEquals(ServerInstallationStatus.INSTALLED, debugRun());
        assertEquals(ServerInstallationStatus.INSTALLED, debugRun());
        assertEquals(ServerInstallationStatus.INSTALLED, debugRun());

        assertEquals(List.of("check", "run", "check", "run", "check", "run"), runs);
    }

    public void testTheNextDebugRunOnlyChecksAfterAFailedRunThatInstalledTheDebugAdapter() throws Exception {
        // A run that reports a failure for a debug adapter that it installed, as a command which prints a warning on
        // its standard error
        results.put("run", false);
        assertEquals(ServerInstallationStatus.INSTALLED, debugRun());

        results.put("check", true);
        assertEquals(ServerInstallationStatus.INSTALLED, debugRun());
        assertEquals(ServerInstallationStatus.INSTALLED, debugRun());

        assertEquals("The next debug run must only check, once", List.of("check", "run", "check"), runs);
    }

    public void testADebugRunAfterASuccessfulRunDoesntCheckAgain() throws Exception {
        results.put("run", true);

        assertEquals(ServerInstallationStatus.INSTALLED, debugRun());
        assertEquals(ServerInstallationStatus.INSTALLED, debugRun());

        assertEquals("The installer must not run again", List.of("check", "run"), runs);
    }

    /**
     * Checks the installation of the debug adapter as a debug run of a run configuration of the project does, and
     * returns how it ended.
     */
    private @NotNull ServerInstallationStatus debugRun() throws Exception {
        // As DAPDebugRunner.executeSaved decides: a debug adapter that counts as installed starts without its installer
        if (DAPDebugRunner.isInstalled(installer)) {
            return ServerInstallationStatus.INSTALLED;
        }
        var installation = DAPDebugRunner.checkInstallation(installer, getProject());
        PlatformTestUtil.waitWithEventsDispatching("The installation must end", installation::isDone, TIMEOUT);
        return installation.get();
    }
}
