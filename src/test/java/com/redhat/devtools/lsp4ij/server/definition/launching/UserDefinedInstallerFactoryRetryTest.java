/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.server.definition.launching;

import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerContext;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerTask;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerTaskFactory;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerManager;
import org.jetbrains.annotations.NotNull;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The installer of a user-defined language server loads again once the factories of installer tasks change when its
 * load failed in a factory, or found no factory for one of its tasks, as one that a plugin which isn't loaded yet
 * brings, instead of keeping that load until its JSON changes. While the factories stay the same, such a load stays, and
 * a complete load stays whatever the factories do.
 */
public class UserDefinedInstallerFactoryRetryTest extends BasePlatformTestCase {

    private static final String TASK = "lsp4ijTestFactoryRetryTask";
    private static final String OTHER_TASK = "lsp4ijTestFactoryRetryOtherTask";

    private static final InstallerTaskFactory WORKING_FACTORY = (json, descriptor) ->
            new InstallerTask(null, "check", null, null, descriptor) {
                @Override
                public boolean run(@NotNull InstallerContext context) {
                    return true;
                }
            };

    @Override
    protected void tearDown() throws Exception {
        try {
            ServerInstallerManager.getInstance().unregisterFactory(TASK);
            ServerInstallerManager.getInstance().unregisterFactory(OTHER_TASK);
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testAnInstallerWhichAFactoryFailedLoadsAgainOnceTheFactoriesChange() {
        var manager = ServerInstallerManager.getInstance();
        var failedLoads = new AtomicInteger();
        manager.registerFactory(TASK, (json, descriptor) -> {
            failedLoads.incrementAndGet();
            throw new IllegalStateException("the factory isn't ready");
        });
        var definition = definitionWithACheckOf(TASK);
        assertNull(definition.getServerInstallerDescriptor());
        assertNotNull(definition.getServerInstallerDescriptorError());
        assertNull("with the same factories, the error stays", definition.getServerInstallerDescriptor());
        assertEquals("with the same factories, the installer isn't loaded again", 1, failedLoads.get());

        manager.registerFactory(TASK, WORKING_FACTORY);
        assertNotNull("the installer loads with the new factory", definition.getServerInstallerDescriptor());
        assertNull(definition.getServerInstallerDescriptorError());
    }

    public void testAnInstallerWithATaskOfAnUnknownTypeLoadsAgainOnceItsFactoryIsRegistered() {
        var manager = ServerInstallerManager.getInstance();
        manager.unregisterFactory(TASK);
        var definition = definitionWithACheckOf(TASK);
        var withoutFactory = definition.getServerInstallerDescriptor();
        assertNotNull(withoutFactory);
        assertNull("without its factory, the installer has no check", withoutFactory.getCheck());
        assertSame("with the same factories, the installer isn't loaded again", withoutFactory,
                definition.getServerInstallerDescriptor());

        manager.registerFactory(TASK, WORKING_FACTORY);
        var withFactory = definition.getServerInstallerDescriptor();
        assertNotNull(withFactory);
        assertNotNull("the installer loads again, with the check of the new factory", withFactory.getCheck());

        manager.registerFactory(OTHER_TASK, WORKING_FACTORY);
        assertSame("a complete installer isn't loaded again when the factories change", withFactory,
                definition.getServerInstallerDescriptor());
    }

    private static @NotNull UserDefinedLanguageServerDefinition definitionWithACheckOf(@NotNull String task) {
        return new UserDefinedLanguageServerDefinition(UUID.randomUUID().toString(), null, "Test server", null, null,
                "test-server", null, Map.of(), false, null, false, null, null, null, null,
                "{\"check\": {\"" + task + "\": {}}}", null);
    }
}
