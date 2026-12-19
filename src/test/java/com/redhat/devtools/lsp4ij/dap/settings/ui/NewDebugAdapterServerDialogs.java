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
package com.redhat.devtools.lsp4ij.dap.settings.ui;

import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplate;
import org.jetbrains.annotations.NotNull;

/**
 * Loads a template in the New Debug Adapter Server dialog, as the user does with Choose template..., for the tests of
 * other packages, as those which render the screenshots of the documentation.
 */
public final class NewDebugAdapterServerDialogs {

    private NewDebugAdapterServerDialogs() {
    }

    /**
     * Loads the given template in the given dialog.
     *
     * @param dialog   the dialog.
     * @param template the template.
     */
    public static void loadFromTemplate(@NotNull NewDebugAdapterServerDialog dialog, @NotNull DAPTemplate template) {
        dialog.loadFromTemplate(template);
    }
}
