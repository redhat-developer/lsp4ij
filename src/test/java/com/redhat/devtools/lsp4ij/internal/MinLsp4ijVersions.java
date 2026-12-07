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
package com.redhat.devtools.lsp4ij.internal;

import org.jetbrains.annotations.NotNull;

import java.util.Objects;

/**
 * Minimum versions of LSP4IJ below, equal to and above the running one, for the tests of #2090.
 */
public final class MinLsp4ijVersions {

    private MinLsp4ijVersions() {
    }

    /**
     * Returns the version of the running LSP4IJ, as 0.30.3-SNAPSHOT.
     */
    public static @NotNull String running() {
        return Objects.requireNonNull(MinLsp4ijVersion.getRunningVersion(), "the version of LSP4IJ");
    }

    /**
     * Returns the version of the running LSP4IJ without its suffix, as 0.30.3.
     */
    public static @NotNull String equal() {
        return running().replaceFirst("[^.\\d].*$", "");
    }

    /**
     * Returns a version older than the running LSP4IJ.
     */
    public static @NotNull String below() {
        return "0.1.0";
    }

    /**
     * Returns a version newer than the running LSP4IJ, the next major version.
     */
    public static @NotNull String above() {
        return (Integer.parseInt(equal().split("\\.")[0]) + 1) + ".0.0";
    }
}
