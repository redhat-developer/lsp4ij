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
package com.redhat.devtools.lsp4ij.installation.definition.tasks;

import com.redhat.devtools.lsp4ij.installation.definition.InstallerContext;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerTask;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerDescriptor;
import com.redhat.devtools.lsp4ij.textmate.InstalledTextMateBundles;
import com.redhat.devtools.lsp4ij.textmate.InstalledTextMateBundles.Bundle;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Installs the TextMate grammars for the colors of the files of the server, in the background (#3045). It always
 * succeeds, as the server works without colors.
 */
@ApiStatus.Internal
public final class TextMateBundleTask extends InstallerTask {

    private final @Nullable Bundle bundle;
    private final @Nullable String error;

    TextMateBundleTask(@Nullable String id,
                       @Nullable String name,
                       @Nullable InstallerTask onFail,
                       @Nullable InstallerTask onSuccess,
                       @Nullable Bundle bundle,
                       @Nullable String error,
                       @NotNull ServerInstallerDescriptor serverInstallerDescriptor) {
        super(id, name, onFail, onSuccess, serverInstallerDescriptor);
        this.bundle = bundle;
        this.error = error;
    }

    /**
     * Returns the bundle, or null if the {@code installer.json} doesn't describe one.
     */
    public @Nullable Bundle getBundle() {
        return bundle;
    }

    @Override
    public boolean run(@NotNull InstallerContext context) {
        if (bundle != null) {
            InstalledTextMateBundles.getInstance().installLater(bundle, context.getProject());
        } else {
            context.printError("The TextMate bundle can't be installed: " + error);
        }
        return true;
    }
}
