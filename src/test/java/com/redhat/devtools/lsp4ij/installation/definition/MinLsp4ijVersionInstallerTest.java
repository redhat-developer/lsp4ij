/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.installation.definition;

import com.google.gson.JsonObject;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.redhat.devtools.lsp4ij.dap.installation.DeclarativeDebugAdapterServerInstaller;
import com.redhat.devtools.lsp4ij.installation.DeclarativeLanguageServerInstaller;
import com.redhat.devtools.lsp4ij.installation.ServerInstallationStatus;
import com.redhat.devtools.lsp4ij.installation.ServerInstaller;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static com.redhat.devtools.lsp4ij.internal.MinLsp4ijVersions.above;
import static com.redhat.devtools.lsp4ij.internal.MinLsp4ijVersions.below;
import static com.redhat.devtools.lsp4ij.internal.MinLsp4ijVersions.equal;
import static com.redhat.devtools.lsp4ij.internal.MinLsp4ijVersions.running;

/**
 * An installer which needs a newer LSP4IJ is neither checked nor run, and a server whose installer it is starts as one
 * without an installer; an installer without a minimum is checked and run as before (#2090).
 */
public class MinLsp4ijVersionInstallerTest extends BasePlatformTestCase {

    private static final int TIMEOUT_SECONDS = 30;

    // The tasks which ran, by name
    private final List<String> executed = new CopyOnWriteArrayList<>();

    public void testAnInstallerWithoutAMinimumOrWhoseMinimumIsThisVersionOrOlderIsCheckedAndRun() {
        for (String minimum : new String[]{null, below(), equal()}) {
            executed.clear();
            var context = new InstallerContext(getProject(), InstallerContext.InstallerAction.CHECK_AND_RUN);
            context.setShowNotification(false);

            assertTrue(minimum, ServerInstallerManager.getInstance().install(installer(minimum, true), context));

            assertEquals(minimum, List.of("check", "run"), executed);
        }
    }

    public void testAnInstallerWhichNeedsANewerLsp4ijIsNeitherCheckedNorRun() {
        for (var action : List.of(InstallerContext.InstallerAction.CHECK, InstallerContext.InstallerAction.RUN,
                InstallerContext.InstallerAction.CHECK_AND_RUN)) {
            executed.clear();
            var context = new InstallerContext(getProject(), action);
            context.setShowNotification(false);

            assertFalse(action.name(), ServerInstallerManager.getInstance().install(installer(above(), true), context));

            assertEmpty(action.name(), executed);
            assertEquals(List.of("The installer \"Test server\" needs LSP4IJ " + above() + " or later, and this is " + running() + "."),
                    context.getStatus().stream().map(InstallerContext.InstallationStatus::message).toList());
        }
    }

    public void testTheStartOfAnInstallerWhichNeedsANewerLsp4ijLetsTheServerStartWithoutIt() {
        // As a server whose installer isn't checkable starts as one without an installer (#2502)
        var context = new InstallerContext(getProject(), InstallerContext.InstallerAction.START);

        assertTrue(ServerInstallerManager.getInstance().start(installer(above(), true), "server", null, context));

        assertEmpty(executed);
        assertNull(context.getStartFailure());
    }

    public void testAnInstallerWhichNeedsANewerLsp4ijSaysSoRatherThanThatItHasNothingToCheck() {
        // As the Check and Install buttons of the installer of a server do, with an installer whose check is a task of a
        // type that this LSP4IJ doesn't know, so that it would have no check
        var installer = new JsonObject();
        installer.addProperty("name", "Test server");
        installer.addProperty("minLsp4ijVersion", above());
        installer.add("check", task("taskOfANewerLsp4ij", "check", true));
        var context = new InstallerContext(getProject(), InstallerContext.InstallerAction.CHECK);

        ServerInstallerManager.getInstance().install(installer.toString(), context);

        assertEquals(List.of("The installer \"Test server\" needs LSP4IJ " + above() + " or later, and this is " + running() + "."),
                context.getStatus().stream().map(InstallerContext.InstallationStatus::message).toList());
    }

    public void testALanguageServerWhoseInstallerNeedsANewerLsp4ijStartsWithoutItsCheckAndItsRun() throws Exception {
        assertStartsWithoutItsInstaller(new TestLanguageServerInstaller(installer(above(), false)));
        // Without a minimum, its check, which fails, and its run
        assertInstalledByItsInstaller(new TestLanguageServerInstaller(installer(null, false)));
    }

    public void testADebugAdapterWhoseInstallerNeedsANewerLsp4ijStartsWithoutItsCheckAndItsRun() throws Exception {
        assertStartsWithoutItsInstaller(new TestDebugAdapterInstaller(installer(above(), false)));
        assertInstalledByItsInstaller(new TestDebugAdapterInstaller(installer(null, false)));
    }

    /**
     * Asserts that the installation of the given server ends at once, without its check and its run, and without
     * counting the server as installed: it is not checkable.
     */
    private void assertStartsWithoutItsInstaller(@NotNull ServerInstaller installer) throws Exception {
        executed.clear();

        var installation = installer.checkInstallation();

        assertTrue("The installation ends at once", installation.isDone());
        assertEquals(ServerInstallationStatus.INSTALLED, installation.get());
        assertEquals("The server isn't counted as installed", ServerInstallationStatus.NOT_INSTALLED, installer.getStatus());
        assertEmpty(executed);
    }

    private void assertInstalledByItsInstaller(@NotNull ServerInstaller installer) throws Exception {
        executed.clear();

        var installation = installer.checkInstallation();
        PlatformTestUtil.waitWithEventsDispatching("The installation must end", installation::isDone, TIMEOUT_SECONDS);

        assertEquals(ServerInstallationStatus.INSTALLED, installation.get());
        assertEquals(List.of("check", "run"), executed);
    }

    /**
     * Returns an installer which is executed at the start of its server, and says the given minimum version of LSP4IJ,
     * with a check, which passes or fails as given, and a run, which record that they ran.
     */
    private @NotNull ServerInstallerDescriptor installer(@Nullable String minimum, boolean checkPasses) {
        var registry = new InstallerTaskRegistry();
        registry.registerFactory("record", (json, descriptor) -> {
            String name = json.get("name").getAsString();
            boolean result = json.get("result").getAsBoolean();
            return new InstallerTask(null, name, null, null, descriptor) {
                @Override
                public boolean run(@NotNull InstallerContext context) {
                    executed.add(name);
                    return result;
                }
            };
        });
        var installer = new JsonObject();
        installer.addProperty("name", "Test server");
        installer.addProperty("executeOnStartServer", true);
        if (minimum != null) {
            installer.addProperty("minLsp4ijVersion", minimum);
        }
        installer.add("check", task("check", checkPasses));
        installer.add("run", task("run", true));
        // A check before the start which fails, so that one which ran would keep the server from starting
        installer.add("start", task("start", false));
        return registry.loadInstaller(installer);
    }

    private static @NotNull JsonObject task(@NotNull String name, boolean result) {
        return task("record", name, result);
    }

    private static @NotNull JsonObject task(@NotNull String type, @NotNull String name, boolean result) {
        var record = new JsonObject();
        record.addProperty("name", name);
        record.addProperty("result", result);
        var task = new JsonObject();
        task.add(type, record);
        return task;
    }

    private static final class TestLanguageServerInstaller extends DeclarativeLanguageServerInstaller {

        private final @NotNull ServerInstallerDescriptor descriptor;

        TestLanguageServerInstaller(@NotNull ServerInstallerDescriptor descriptor) {
            this.descriptor = descriptor;
        }

        @Override
        protected @Nullable ServerInstallerDescriptor getServerInstallerDescriptor() {
            return descriptor;
        }
    }

    private static final class TestDebugAdapterInstaller extends DeclarativeDebugAdapterServerInstaller {

        private final @NotNull ServerInstallerDescriptor descriptor;

        TestDebugAdapterInstaller(@NotNull ServerInstallerDescriptor descriptor) {
            this.descriptor = descriptor;
        }

        @Override
        protected @Nullable ServerInstallerDescriptor getServerInstallerDescriptor() {
            return descriptor;
        }
    }
}
