/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.installation.updates;

import com.intellij.util.messages.Topic;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

/**
 * Listens to the releases which a server installed, and the latest ones which the check for a newer release found,
 * as the LSP Consoles and the Installer tab do, to show when a newer release is available (#2835).
 */
@ApiStatus.Internal
public interface InstalledReleasesListener {

    @Topic.AppLevel
    Topic<InstalledReleasesListener> TOPIC = new Topic<>(InstalledReleasesListener.class,
            Topic.BroadcastDirection.NONE);

    /**
     * Called when the releases of the given server change, on any thread.
     *
     * @param serverKey the key of the server, as {@link InstalledReleases#languageServerKey(String)} gives it.
     */
    void releasesChanged(@NotNull String serverKey);
}
