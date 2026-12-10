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
 * A DAP run configuration without a debug adapter keeps the default configurations of its "Use the configuration:"
 * drop-downs when it is saved and reopened, as does one whose debug adapter is no longer found. It stores the id of
 * NONE, which the drop-downs didn't fill their entries for, so that the next save lost the selected ids (#2554).
 */
public class DAPSettingsEditorServerNoneTest extends BasePlatformTestCase {

    public void testARunConfigurationWithoutADebugAdapterKeepsItsDefaultConfigurations() throws Exception {
        assertTheDefaultConfigurationsAreKept(null);
    }

    public void testARunConfigurationWhoseDebugAdapterIsNoLongerFoundKeepsItsDefaultConfigurations() throws Exception {
        assertTheDefaultConfigurationsAreKept("a-debug-adapter-which-was-removed");
    }

    private void assertTheDefaultConfigurationsAreKept(@Nullable String serverId) throws Exception {
        var configuration = create();
        configuration.setServerId(serverId);

        // A new editor for each opening, as the IDE creates one for each time the dialog opens
        for (int round = 1; round <= 3; round++) {
            var editor = new DAPSettingsEditor(getProject());
            Disposer.register(getTestRootDisposable(), editor);
            editor.resetFrom(configuration);
            editor.applyTo(configuration);

            assertEquals("after round " + round, UserDefinedDebugAdapterServerDefinition.NONE.getId(),
                    configuration.getServerId());
            assertEquals("after round " + round, "default_launch", configuration.getLaunchConfigurationId());
            assertEquals("after round " + round, "default_attach", configuration.getAttachConfigurationId());
        }
    }

    private @NotNull DAPRunConfiguration create() {
        var factory = DAPConfigurationType.getInstance().getConfigurationFactories()[0];
        return (DAPRunConfiguration) RunManager.getInstance(getProject()).createConfiguration("test", factory).getConfiguration();
    }
}
