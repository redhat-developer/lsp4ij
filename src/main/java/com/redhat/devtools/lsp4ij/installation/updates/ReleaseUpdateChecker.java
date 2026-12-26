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

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerTask;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerDescriptor;
import com.redhat.devtools.lsp4ij.installation.definition.tasks.DownloadTask;
import com.redhat.devtools.lsp4ij.installation.download.AssetFetcher;
import com.redhat.devtools.lsp4ij.installation.download.Reporter;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.VisibleForTesting;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.Supplier;

/**
 * Checks whether a newer release of what the installer of a server downloaded is available (#2835): the downloads of
 * its {@code run} look up their latest release again, as an installation would, without downloading it, at most once
 * a day for each server, when the server starts. The check says nothing when a lookup finds no release, as when the
 * rate limit of the GitHub API is reached, and doesn't use more of it than an installation: one request a day for each
 * download, with the token of the settings when one is set.
 */
@ApiStatus.Internal
public final class ReleaseUpdateChecker {

    private static final Logger LOGGER = LoggerFactory.getLogger(ReleaseUpdateChecker.class);

    // The check says nothing, in no console
    private static final Reporter SILENT = new Reporter() {
        @Override
        public void setText(@NotNull String text) {
        }

        @Override
        public void setText(@NotNull String text, @NotNull Exception e) {
        }

        @Override
        public void checkCanceled() {
        }
    };

    private ReleaseUpdateChecker() {
    }

    /**
     * Checks, in the background, whether a newer release of what the installer of the given server downloaded is
     * available, if its last installation or check is a day old or older.
     *
     * @param serverKey  the key of the server, as {@link InstalledReleases#languageServerKey(String)} gives it.
     * @param descriptor the installer of the server, which gives null if it has none, got only if a check is due.
     */
    public static void checkIfDue(@NotNull String serverKey,
                                  @NotNull Supplier<@Nullable ServerInstallerDescriptor> descriptor) {
        try {
            long now = System.currentTimeMillis();
            List<String> lookups = InstalledReleases.getInstance().claimCheck(serverKey, now);
            if (lookups.isEmpty()) {
                return;
            }
            ApplicationManager.getApplication().executeOnPooledThread(() -> {
                ServerInstallerDescriptor installer = descriptor.get();
                if (installer != null) {
                    check(serverKey, installer, lookups, now);
                }
            });
        } catch (ProcessCanceledException e) {
            throw e;
        } catch (RuntimeException e) {
            // As when the IDE closes: the start of the server, which this follows, goes on
            LOGGER.warn("Cannot check whether a newer release of {} is available", serverKey, e);
        }
    }

    /**
     * Looks up the latest release of each of the given lookups of the downloads of the given installer, and keeps
     * those which it finds.
     *
     * @param serverKey  the key of the server.
     * @param descriptor the installer of the server.
     * @param lookups    the lookups whose release was installed.
     * @param claimedAt  the time at which {@link InstalledReleases#claimCheck} claimed the check.
     */
    @VisibleForTesting
    public static void check(@NotNull String serverKey,
                             @NotNull ServerInstallerDescriptor descriptor,
                             @NotNull List<String> lookups,
                             long claimedAt) {
        Map<String, String> latest = new HashMap<>();
        Set<String> lookupsOfTheInstaller = new HashSet<>();
        for (DownloadTask download : getDownloads(descriptor.getRun())) {
            var info = download.getAssetFetcherInfo();
            String lookup = info != null ? info.assetFetcher().getLookup(info.releaseMatcher(), info.assetMatcher())
                    : null;
            if (lookup != null) {
                lookupsOfTheInstaller.add(lookup);
            }
            if (lookup == null || !lookups.contains(lookup) || latest.containsKey(lookup)) {
                continue;
            }
            try {
                AssetFetcher.FoundAsset found = info.assetFetcher().findLatestAsset(info.releaseMatcher(),
                        info.assetMatcher(), SILENT);
                if (found != null && found.release() != null) {
                    latest.put(lookup, found.release());
                }
            } catch (CancellationException e) {
                return;
            } catch (RuntimeException e) {
                LOGGER.debug("Cannot check the latest release of {} for {}", lookup, serverKey, e);
            }
        }
        // Also without a release found: the releases of lookups which the installer no longer has are forgotten
        InstalledReleases.getInstance().checked(serverKey, claimedAt, latest, lookupsOfTheInstaller);
    }

    /**
     * Returns the downloads of the given task, and of the tasks which follow it, on success or on failure.
     *
     * @param task the task, or null.
     * @return the downloads, in the order of the tasks.
     */
    static @NotNull List<DownloadTask> getDownloads(@Nullable InstallerTask task) {
        List<DownloadTask> downloads = new ArrayList<>();
        Set<InstallerTask> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        List<InstallerTask> pending = new ArrayList<>();
        if (task != null) {
            pending.add(task);
        }
        while (!pending.isEmpty()) {
            InstallerTask next = pending.remove(0);
            if (!visited.add(next)) {
                continue;
            }
            if (next instanceof DownloadTask download) {
                downloads.add(download);
            }
            if (next.getOnSuccess() != null) {
                pending.add(next.getOnSuccess());
            }
            if (next.getOnFail() != null) {
                pending.add(next.getOnFail());
            }
        }
        return downloads;
    }
}
