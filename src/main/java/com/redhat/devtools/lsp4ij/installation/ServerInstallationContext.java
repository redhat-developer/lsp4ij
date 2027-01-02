/*******************************************************************************
 * Copyright (c) 2025 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.installation;

import com.intellij.notification.Notification;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.function.Consumer;

/**
 * Context information used during the installation process of a server.
 * <p>
 * This class encapsulates options such as whether the installation should be forced
 * and whether the server should be started automatically after installation.
 */
public class ServerInstallationContext {

    private boolean forceInstall;
    private boolean startServerAfterInstallation;
    private boolean askBeforeGlobalInstall;
    private boolean userInitiated;
    private @Nullable Consumer<@NotNull Notification> notificationListener;
    private @Nullable Consumer<@NotNull Notification> notificationPreparer;

    /**
     * Creates a new {@code ServerInstallationContext} with default settings:
     * <ul>
     *     <li>{@code forceInstall} set to {@code false}</li>
     *     <li>{@code startServerAfterInstallation} set to {@code true}</li>
     *     <li>{@code askBeforeGlobalInstall} set to {@code false}</li>
     * </ul>
     */
    public ServerInstallationContext() {
        setForceInstall(false);
        setStartServerAfterInstallation(true);
    }

    /**
     * Returns whether the installation should be forced.
     * <p>
     * If {@code true}, the installation process will proceed even if the server
     * appears to be already installed.
     *
     * @return {@code true} if installation should be forced, {@code false} otherwise.
     */
    public boolean isForceInstall() {
        return forceInstall;
    }

    /**
     * Sets whether the installation should be forced.
     *
     * @param forceInstall {@code true} to force installation, {@code false} otherwise.
     * @return this {@code ServerInstallationContext} instance for chaining.
     */
    public @NotNull ServerInstallationContext setForceInstall(boolean forceInstall) {
        this.forceInstall = forceInstall;
        return this;
    }

    /**
     * Returns whether the server must be started automatically after installation.
     *
     * @return {@code true} if the server should start after installation, {@code false} otherwise.
     */
    public boolean isStartServerAfterInstallation() {
        return startServerAfterInstallation;
    }

    /**
     * Sets whether the server must be started automatically after installation.
     *
     * @param startServerAfterInstallation {@code true} to start the server after installation, {@code false} otherwise.
     * @return this {@code ServerInstallationContext} instance for chaining.
     */
    public @NotNull ServerInstallationContext setStartServerAfterInstallation(boolean startServerAfterInstallation) {
        this.startServerAfterInstallation = startServerAfterInstallation;
        return this;
    }

    /**
     * Returns whether an installer which installs its server into the user's environment outside LSP4IJ, one with
     * {@code "scope": "global"}, asks the user before it installs the server, once its check found the server not
     * installed (#1958): as when the start of the server checks the installation, which the user didn't ask for. An
     * installation which the user asked for, as with the Install and Reinstall actions of the settings page, doesn't ask.
     *
     * @return {@code true} if an installer with {@code "scope": "global"} asks before it installs the server,
     * {@code false} otherwise.
     */
    public boolean isAskBeforeGlobalInstall() {
        return askBeforeGlobalInstall;
    }

    /**
     * Sets whether an installer which installs its server into the user's environment outside LSP4IJ, one with
     * {@code "scope": "global"}, asks the user before it installs the server.
     *
     * @param askBeforeGlobalInstall {@code true} to ask before such an installer installs the server, {@code false}
     *                               otherwise.
     * @return this {@code ServerInstallationContext} instance for chaining.
     */
    public @NotNull ServerInstallationContext setAskBeforeGlobalInstall(boolean askBeforeGlobalInstall) {
        this.askBeforeGlobalInstall = askBeforeGlobalInstall;
        return this;
    }

    /**
     * Returns an optional listener notified alongside IDE notifications produced during installation.
     */
    @ApiStatus.Internal
    public @Nullable Consumer<@NotNull Notification> getNotificationListener() {
        return notificationListener;
    }

    /**
     * Sets an optional listener notified alongside IDE notifications produced during installation.
     */
    @ApiStatus.Internal
    public @NotNull ServerInstallationContext setNotificationListener(@Nullable Consumer<@NotNull Notification> notificationListener) {
        this.notificationListener = notificationListener;
        return this;
    }

    /**
     * Returns an optional preparer notified immediately before IDE notifications are published during installation.
     */
    @ApiStatus.Internal
    public @Nullable Consumer<@NotNull Notification> getNotificationPreparer() {
        return notificationPreparer;
    }

    /**
     * Sets an optional preparer notified immediately before IDE notifications are published during installation.
     */
    @ApiStatus.Internal
    public @NotNull ServerInstallationContext setNotificationPreparer(@Nullable Consumer<@NotNull Notification> notificationPreparer) {
        this.notificationPreparer = notificationPreparer;
        return this;
    }

    /**
     * Returns whether this installation was triggered explicitly by a user action rather than automatic server startup.
     */
    @ApiStatus.Internal
    public boolean isUserInitiated() {
        return userInitiated;
    }

    /**
     * Sets whether this installation was triggered explicitly by a user action.
     */
    @ApiStatus.Internal
    public @NotNull ServerInstallationContext setUserInitiated(boolean userInitiated) {
        this.userInitiated = userInitiated;
        return this;
    }
}
