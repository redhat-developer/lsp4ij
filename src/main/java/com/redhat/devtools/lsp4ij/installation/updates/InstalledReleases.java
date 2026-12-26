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
import com.intellij.openapi.components.PersistentStateComponent;
import com.intellij.openapi.components.RoamingType;
import com.intellij.openapi.components.State;
import com.intellij.openapi.components.Storage;
import com.intellij.util.xmlb.annotations.Attribute;
import com.intellij.util.xmlb.annotations.Tag;
import com.intellij.util.xmlb.annotations.XCollection;
import com.intellij.util.xmlb.annotations.XMap;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerContext.DownloadedRelease;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;

/**
 * The releases which the installers of the language servers and debug adapters downloaded, and the latest ones which
 * the check for a newer release found, to say when a newer release is available (#2835). An installation through a
 * lookup of a GitHub release or a Maven artifact keeps its release; a download of a fixed {@code url}, as a version or
 * a snapshot, keeps none, and has no update to show.
 * <p>
 * They are kept for the IDE, as the servers are installed for it, and don't roam: another computer has its own
 * installations.
 */
@ApiStatus.Internal
@State(name = "LSP4IJInstalledReleases",
        storages = @Storage(value = "lsp4ij-installed-releases.xml", roamingType = RoamingType.DISABLED))
public final class InstalledReleases implements PersistentStateComponent<InstalledReleases.ReleasesState> {

    /**
     * How long after an installation or a check the next check waits: a day, so that the check costs one request of
     * the GitHub API a day for each download of a server, whose rate limit without a token is 60 an hour.
     */
    public static final long CHECK_INTERVAL_MILLIS = TimeUnit.DAYS.toMillis(1);

    private @NotNull ReleasesState state = new ReleasesState();

    public static @NotNull InstalledReleases getInstance() {
        return ApplicationManager.getApplication().getService(InstalledReleases.class);
    }

    /**
     * Returns the key of the given language server, under which its releases are kept.
     *
     * @param id the id of the language server.
     * @return the key of the language server.
     */
    public static @NotNull String languageServerKey(@NotNull String id) {
        return "lsp:" + id;
    }

    /**
     * Returns the id of the language server of the given key, or null if the key is that of a debug adapter.
     *
     * @param serverKey the key of a server.
     * @return the id of the language server, or null.
     */
    public static @Nullable String languageServerId(@NotNull String serverKey) {
        return serverKey.startsWith("lsp:") ? serverKey.substring("lsp:".length()) : null;
    }

    /**
     * Returns the key of the given debug adapter, under which its releases are kept.
     *
     * @param id the id of the debug adapter.
     * @return the key of the debug adapter.
     */
    public static @NotNull String debugAdapterKey(@NotNull String id) {
        return "dap:" + id;
    }

    /**
     * A newer release of what a download of a server installed.
     *
     * @param lookup    what the download looks up, as {@code github:owner/repo:asset}.
     * @param installed the release which it installed.
     * @param latest    the latest release, which the check found.
     */
    public record Update(@NotNull String lookup, @NotNull String installed, @NotNull String latest) {
    }

    /**
     * Keeps the releases which a successful run of the installer of the given server downloaded, which replace those
     * of its earlier installation. A run which downloaded nothing, as one which only runs {@code npm install}, leaves
     * them as they were; a run whose downloads have no known release, as a download of a fixed {@code url}, forgets
     * them, and the server shows no update. The next check is a day later: the run installed the latest release.
     *
     * @param serverKey  the key of the server.
     * @param downloaded the releases which the run downloaded.
     * @param now        the current time, in milliseconds.
     */
    public void installed(@NotNull String serverKey, @NotNull List<DownloadedRelease> downloaded, long now) {
        if (downloaded.isEmpty()) {
            return;
        }
        var server = new ServerReleases();
        server.checked = now;
        downloaded.stream()
                .filter(release -> release.lookup() != null && release.release() != null)
                .forEach(release -> server.releases.add(new Release(release.lookup(), release.release())));
        synchronized (this) {
            // A new map, rather than a change of the one that a save of the settings may be writing
            Map<String, ServerReleases> servers = new TreeMap<>(state.servers);
            if (server.releases.isEmpty()) {
                servers.remove(serverKey);
            } else {
                servers.put(serverKey, server);
            }
            state.servers = servers;
        }
        changed(serverKey);
    }

    /**
     * Returns the lookups to check for a newer release of the given server, if its last installation or check is a day
     * old or older, and marks it as checked at the given time, so that nothing else checks it until a day later, even
     * if the check fails, as without a network: the check says nothing then.
     *
     * @param serverKey the key of the server.
     * @param now       the current time, in milliseconds, which {@link #checked} is given back.
     * @return the lookups of the downloads to check, or an empty list if none is due.
     */
    public synchronized @NotNull List<String> claimCheck(@NotNull String serverKey, long now) {
        ServerReleases server = state.servers.get(serverKey);
        if (server == null || server.releases.isEmpty() || now - server.checked < CHECK_INTERVAL_MILLIS) {
            return List.of();
        }
        server.checked = now;
        return server.releases.stream().map(release -> release.lookup).filter(Objects::nonNull).distinct().toList();
    }

    /**
     * Keeps the latest releases which the check that {@link #claimCheck} claimed at the given time found for the
     * downloads of the given server, and forgets the releases of the lookups which its installer no longer has, as
     * once it downloads a fixed {@code url}. A check which ended after an installation of the server, which may have
     * installed a newer release than the check found, changes nothing.
     *
     * @param serverKey the key of the server.
     * @param claimedAt the time which {@link #claimCheck} was given.
     * @param latest    the latest release of each lookup that the check found, by lookup.
     * @param lookups   the lookups of the downloads of the installer now.
     */
    public void checked(@NotNull String serverKey,
                        long claimedAt,
                        @NotNull Map<String, String> latest,
                        @NotNull Set<String> lookups) {
        synchronized (this) {
            ServerReleases server = state.servers.get(serverKey);
            if (server == null || server.checked != claimedAt) {
                // Installed again, or forgotten, while it was checked
                return;
            }
            List<Release> releases = new ArrayList<>();
            boolean changed = false;
            for (Release release : server.releases) {
                if (release.lookup == null || !lookups.contains(release.lookup)) {
                    changed = true;
                    continue;
                }
                String found = latest.get(release.lookup);
                changed |= found != null && !found.equals(release.latest);
                releases.add(new Release(release.lookup, release.installed, found != null ? found : release.latest));
            }
            if (!changed) {
                return;
            }
            // A new map and a new list, rather than changes of those that a save of the settings may be writing
            Map<String, ServerReleases> servers = new TreeMap<>(state.servers);
            if (releases.isEmpty()) {
                servers.remove(serverKey);
            } else {
                var checkedServer = new ServerReleases();
                checkedServer.checked = server.checked;
                checkedServer.releases = releases;
                servers.put(serverKey, checkedServer);
            }
            state.servers = servers;
        }
        changed(serverKey);
    }

    /**
     * Returns the newer release of what the installer of the given server downloaded, which the last check found, or
     * null if there is none.
     *
     * @param serverKey the key of the server.
     * @return the newer release, or null.
     */
    public synchronized @Nullable Update getUpdate(@NotNull String serverKey) {
        ServerReleases server = state.servers.get(serverKey);
        if (server == null) {
            return null;
        }
        return server.releases.stream()
                .filter(release -> release.lookup != null && release.installed != null && release.latest != null
                        && !release.latest.equals(release.installed))
                .findFirst()
                .map(release -> new Update(release.lookup, release.installed, release.latest))
                .orElse(null);
    }

    private static void changed(@NotNull String serverKey) {
        ApplicationManager.getApplication().getMessageBus().syncPublisher(InstalledReleasesListener.TOPIC)
                .releasesChanged(serverKey);
    }

    @Override
    public synchronized @NotNull ReleasesState getState() {
        return state;
    }

    @Override
    public synchronized void loadState(@NotNull ReleasesState state) {
        this.state = state;
    }

    /**
     * The releases of the servers, by key.
     */
    public static final class ReleasesState {
        @XMap(propertyElementName = "servers", entryTagName = "server", keyAttributeName = "key")
        public Map<String, ServerReleases> servers = new TreeMap<>();
    }

    /**
     * The releases of the downloads of a server, and when it was last installed or checked.
     */
    @Tag("releases")
    public static final class ServerReleases {
        @Attribute("checked")
        public long checked;
        @XCollection(style = XCollection.Style.v2)
        public List<Release> releases = new ArrayList<>();
    }

    /**
     * The release which a download installed, and the latest one which the check found.
     */
    @Tag("release")
    public static final class Release {
        @Attribute("lookup")
        public String lookup;
        @Attribute("installed")
        public String installed;
        @Attribute("latest")
        public String latest;

        public Release() {
        }

        Release(@NotNull String lookup, @NotNull String installed) {
            this(lookup, installed, null);
        }

        Release(@NotNull String lookup, @Nullable String installed, @Nullable String latest) {
            this.lookup = lookup;
            this.installed = installed;
            this.latest = latest;
        }
    }
}
