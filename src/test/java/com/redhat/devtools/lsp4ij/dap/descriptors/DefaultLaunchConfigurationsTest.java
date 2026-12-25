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
package com.redhat.devtools.lsp4ij.dap.descriptors;

import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptorFactory.DEFAULT_ATTACH_CONFIGURATION_ARRAY;
import static com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptorFactory.DEFAULT_LAUNCH_CONFIGURATIONS;
import static com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptorFactory.DEFAULT_LAUNCH_CONFIGURATION_ARRAY;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The launch configurations of a debug adapter which gives none of its own, which every such debug adapter shares,
 * can't be changed (#2750).
 */
class DefaultLaunchConfigurationsTest {

    @Test
    void theDefaultLaunchConfigurationsCantBeChanged() {
        LaunchConfiguration other = new LaunchConfiguration("other", "Other", "{}", DebugMode.LAUNCH);

        assertThrows(UnsupportedOperationException.class, () -> DEFAULT_LAUNCH_CONFIGURATIONS.set(0, other));
        assertThrows(UnsupportedOperationException.class, () -> DEFAULT_LAUNCH_CONFIGURATIONS.add(other));
        assertThrows(UnsupportedOperationException.class, () -> DEFAULT_LAUNCH_CONFIGURATIONS.remove(0));

        assertEquals(List.of(DEFAULT_LAUNCH_CONFIGURATION_ARRAY[0], DEFAULT_ATTACH_CONFIGURATION_ARRAY[0]),
                DEFAULT_LAUNCH_CONFIGURATIONS);
    }

    @Test
    void theDefaultLaunchConfigurationsDontContainNull() {
        // As the debug session panel asks of the configurations of a factory, which can't fail for a null
        assertFalse(DEFAULT_LAUNCH_CONFIGURATIONS.contains(null));
    }
}
