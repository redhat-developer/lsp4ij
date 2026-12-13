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
package com.redhat.devtools.lsp4ij.dap.configurations;

import com.intellij.execution.RunManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * A DAP run configuration without a debug adapter keeps the default configurations which it refers to when it is saved
 * and reopened, as does one whose debug adapter is no longer found (#2554). The editor showed no configuration for the
 * id of NONE, which it stored, so that the next save lost the ids. It no longer has an entry for NONE, and keeps the id
 * of the debug adapter as it is stored (#2556).
 */
public class DAPSettingsEditorServerNoneTest extends BasePlatformTestCase {

    public void testARunConfigurationWithoutADebugAdapterKeepsItsDefaultConfigurations() throws Exception {
        assertTheDefaultConfigurationsAreKept(null, null);
    }

    public void testARunConfigurationWithNoneKeepsItsDefaultConfigurations() throws Exception {
        // As the editor of an older LSP4IJ stored it for no debug adapter
        String none = UserDefinedDebugAdapterServerDefinition.NONE.getId();
        assertTheDefaultConfigurationsAreKept(none, none);
    }

    public void testARunConfigurationWhoseDebugAdapterIsNoLongerFoundKeepsItsDefaultConfigurations() throws Exception {
        assertTheDefaultConfigurationsAreKept("a-debug-adapter-which-was-removed", "a-debug-adapter-which-was-removed");
    }

    private void assertTheDefaultConfigurationsAreKept(@Nullable String serverId,
                                                       @Nullable String expectedServerId) throws Exception {
        var configuration = create();
        configuration.setServerId(serverId);
        // As a run configuration created from a file of a debug adapter without debug configurations refers to them
        configuration.setLaunchConfigurationId("default_launch");
        configuration.setAttachConfigurationId("default_attach");

        // A new editor for each opening, as the IDE creates one for each time the dialog opens
        for (int round = 1; round <= 3; round++) {
            var editor = new DAPSettingsEditor(getProject());
            Disposer.register(getTestRootDisposable(), editor);
            editor.resetFrom(configuration);
            editor.applyTo(configuration);

            assertEquals("after round " + round, expectedServerId, configuration.getServerId());
            assertEquals("after round " + round, "default_launch", configuration.getLaunchConfigurationId());
            assertEquals("after round " + round, "default_attach", configuration.getAttachConfigurationId());
        }
    }

    private @NotNull DAPRunConfiguration create() {
        var factory = DAPConfigurationType.getInstance().getConfigurationFactories()[0];
        return (DAPRunConfiguration) RunManager.getInstance(getProject()).createConfiguration("test", factory).getConfiguration();
    }
}
