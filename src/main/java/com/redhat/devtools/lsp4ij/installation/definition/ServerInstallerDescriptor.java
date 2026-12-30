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
package com.redhat.devtools.lsp4ij.installation.definition;

import com.intellij.openapi.util.text.StringUtil;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.internal.MinLsp4ijVersion;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/**
 * Describes an installable server by declaring the installer tasks associated with it.
 * <p>
 * A server installer descriptor holds:
 * <ul>
 *     <li>a server installer {@code name},</li>
 *     <li>an {@link InstallerTaskRegistry} containing all known task implementations,</li>
 *     <li>an optional {@code check} task used to verify installation,</li>
 *     <li>an optional {@code run} task used to perform the installation or launch process,</li>
 *     <li>an optional {@code start} task, which runs before each start of the server, after its installation is
 *     checked, in the directory where the server starts, as a check that the runtime which the server needs runs
 *     there (#2502).</li>
 * </ul>
 * This class is used during server installation workflows to identify and execute the appropriate tasks.
 */
public class ServerInstallerDescriptor {

    /**
     * Where an installer installs its server, as the {@code scope} of its {@code installer.json} says (#1958).
     */
    public enum Scope {

        /**
         * The installer installs its server for LSP4IJ alone, as into {@code ~/.lsp4ij}: it runs without asking. This
         * is the scope of an installer without {@code scope}, or with {@code "scope": "lsp4ij"}.
         */
        LSP4IJ,

        /**
         * The installer installs its server into the user's environment outside LSP4IJ, as {@code go install},
         * {@code gem install} or {@code pip install} do: LSP4IJ asks the user before it runs it by itself. This is the
         * scope of an installer with {@code "scope": "global"}, or with a scope that LSP4IJ doesn't know, which it
         * treats as the one which asks.
         */
        GLOBAL;

        /**
         * Returns the scope which the given value of the {@code scope} of an {@code installer.json} says.
         *
         * @param scope the value of {@code scope}, or null when the installer has none.
         * @return {@link #LSP4IJ} for no value or {@code "lsp4ij"}, and {@link #GLOBAL} otherwise.
         */
        public static @NotNull Scope of(@Nullable String scope) {
            return scope == null || "lsp4ij".equalsIgnoreCase(scope.trim()) ? LSP4IJ : GLOBAL;
        }
    }

    /**
     * The property of the folder where an installer installs its server, which its tasks take as
     * {@code ${serverDist}}. An installer which doesn't declare it in its {@code properties} gets the folder of its
     * {@code id} ({@link #getDefaultServerDist(ServerKind, String)}, #2699).
     */
    public static final @NotNull String SERVER_DIST_PROPERTY = "serverDist";

    // An id which is one folder name, so that the folder of the server is a folder of ~/.lsp4ij/lsp or ~/.lsp4ij/dap,
    // and which doesn't end with a period, which Windows drops from a folder name (#2871)
    private static final @NotNull Pattern SERVER_DIST_ID =
            Pattern.compile("[A-Za-z0-9_](?:[A-Za-z0-9._-]*[A-Za-z0-9_-])?");

    // The names which Windows reserves for its devices, also with an extension, as nul.server, on every system, so that
    // the author of an installer on macOS or Linux finds out too (#2871)
    private static final @NotNull Pattern WINDOWS_RESERVED_NAME =
            Pattern.compile("(?:CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(?:\\..*)?", Pattern.CASE_INSENSITIVE);

    /**
     * What an installer installs, which says where it installs it by default, as {@code ${serverDist}} (#2699).
     */
    public enum ServerKind {

        /**
         * A language server, which its installer installs by default into {@code ~/.lsp4ij/lsp/<id>}.
         */
        LANGUAGE_SERVER("lsp", "language server", "server.kind.language.server"),

        /**
         * A debug adapter, which its installer installs by default into {@code ~/.lsp4ij/dap/<id>}.
         */
        DEBUG_ADAPTER("dap", "debug adapter", "server.kind.debug.adapter");

        private final @NotNull String folder;
        private final @NotNull String englishName;
        private final @NotNull String nameKey;

        ServerKind(@NotNull String folder, @NotNull String englishName, @NotNull String nameKey) {
            this.folder = folder;
            this.englishName = englishName;
            this.nameKey = nameKey;
        }

        /**
         * Returns the folder of {@code ~/.lsp4ij} where the installers of this kind of server install their servers by
         * default, as {@code lsp}.
         *
         * @return the folder of {@code ~/.lsp4ij}.
         */
        public @NotNull String getFolder() {
            return folder;
        }

        /**
         * Returns the given name of a server with this kind, as {@code Ruby LSP (language server)}, for the title of a
         * notification: a project can use a language server and a debug adapter for the same language (#2974). A name
         * which says the kind already, as {@code PHP Language Server (php-lsp)}, stays as it is.
         *
         * @param serverName    the name of the server.
         * @param instanceLabel the label which says which instance of the server it is, or null for none.
         * @return the name with the kind, and with the label if there is one.
         */
        @ApiStatus.Internal
        public @NotNull String describe(@NotNull String serverName, @Nullable String instanceLabel) {
            String kind = LanguageServerBundle.message(nameKey);
            // Most names are in English, also those which show in an IDE in another language
            if (StringUtil.containsIgnoreCase(serverName, englishName)
                    || StringUtil.containsIgnoreCase(serverName, kind)) {
                return instanceLabel == null ? serverName
                        : LanguageServerBundle.message("server.name.with.kind", serverName, instanceLabel);
            }
            return instanceLabel == null ? LanguageServerBundle.message("server.name.with.kind", serverName, kind)
                    : LanguageServerBundle.message("server.name.with.kind.and.instance", serverName, kind,
                    instanceLabel);
        }
    }

    /**
     * Returns the folder where an installer which doesn't declare {@code serverDist} installs its server, its
     * {@code ${serverDist}}: {@code $USER_HOME$/.lsp4ij/lsp/<id>} for a language server and
     * {@code $USER_HOME$/.lsp4ij/dap/<id>} for a debug adapter, where {@code id} is the {@code id} of the installer, as
     * the bundled installers declared it up to LSP4IJ 0.31.0 (#2699).
     *
     * @param kind what the installer installs.
     * @param id   the {@code id} of the installer, or null if it has none.
     * @return the folder of the server, with the macro {@code $USER_HOME$}, or null when the id is missing or isn't one
     * folder name, as {@code ../server}, ends with a period, as {@code my-server.}, or is a name which Windows
     * reserves, as {@code con} or {@code nul.server}, so that the installer has no default {@code ${serverDist}}.
     */
    public static @Nullable String getDefaultServerDist(@NotNull ServerKind kind, @Nullable String id) {
        if (id == null || !SERVER_DIST_ID.matcher(id).matches() || WINDOWS_RESERVED_NAME.matcher(id).matches()) {
            return null;
        }
        return "$USER_HOME$/.lsp4ij/" + kind.getFolder() + "/" + id;
    }

    private final @NotNull String name;
    private final boolean executeOnStartServer;
    private final @NotNull InstallerTaskRegistry installerTaskRegistry;
    private final @NotNull Map<String, Object> properties;
    private @Nullable InstallerTask check;
    private @Nullable InstallerTask run;
    private @Nullable InstallerTask start;
    private @Nullable String minLsp4ijVersion;
    private @Nullable ServerKind serverKind;
    private @NotNull Scope scope = Scope.LSP4IJ;
    // Whether the start of a server reported that this installer needs a newer LSP4IJ
    private final AtomicBoolean newerLsp4ijReported = new AtomicBoolean();
    // Whether a task of the installer names a type which no factory of installer tasks knew when it was loaded
    private volatile boolean unresolvedTask;

    public ServerInstallerDescriptor(@NotNull String name,
                                     boolean executeOnStartServer,
                                     @NotNull InstallerTaskRegistry installerTaskRegistry) {
        this.name = name;
        this.executeOnStartServer = executeOnStartServer;
        this.properties = new HashMap<>();
        this.installerTaskRegistry = installerTaskRegistry;
    }

    public @NotNull String getName() {
        return name;
    }

    /**
     * Returns the name of this installer with the kind of its server, as {@code Ruby LSP (language server)}, or only
     * its name if the kind is unknown, as for an installer which another plugin loads without it.
     *
     * @return the name of this installer for the title of a notification.
     */
    @ApiStatus.Internal
    public @NotNull String getNameWithKind() {
        return serverKind != null ? serverKind.describe(name, null) : name;
    }

    void setServerKind(@Nullable ServerKind serverKind) {
        this.serverKind = serverKind;
    }

    public boolean isExecuteOnStartServer() {
        return executeOnStartServer;
    }

    public @Nullable InstallerTask getCheck() {
        return check;
    }

    public @Nullable InstallerTask getRun() {
        return run;
    }

    public void setCheck(@Nullable InstallerTask check) {
        this.check = check;
    }

    public void setRun(@Nullable InstallerTask run) {
        this.run = run;
    }

    /**
     * Returns the {@code start} task of the installer, which runs before each start of the server, as each debug
     * session or each start of a language server, in the directory where the server starts, or null if it has none
     * (#2502). It runs once the installation is checked, and the server doesn't start if it fails.
     *
     * @return the {@code start} task, or null.
     */
    public @Nullable InstallerTask getStart() {
        return start;
    }

    public void setStart(@Nullable InstallerTask start) {
        this.start = start;
    }

    public void addProperty(@NotNull String key, @Nullable Object value) {
        properties.put(key, value);
    }

    public @NotNull Map<String, Object> getProperties() {
        return properties;
    }

    public @NotNull InstallerTaskRegistry getStepActionRegistry() {
        return installerTaskRegistry;
    }

    /**
     * Returns the minimum version of LSP4IJ that the {@code installer.json} says, {@code minLsp4ijVersion}, or null
     * when it says none (#2090).
     *
     * @return the minimum version of LSP4IJ of the installer, or null.
     */
    public @Nullable String getMinLsp4ijVersion() {
        return minLsp4ijVersion;
    }

    public void setMinLsp4ijVersion(@Nullable String minLsp4ijVersion) {
        this.minLsp4ijVersion = minLsp4ijVersion;
    }

    /**
     * Returns where the installer installs its server, as the {@code scope} of the {@code installer.json} says:
     * {@link Scope#GLOBAL} when it installs into the user's environment outside LSP4IJ, so that LSP4IJ asks the user
     * before it runs it by itself (#1958), and {@link Scope#LSP4IJ} otherwise.
     *
     * @return where the installer installs its server.
     */
    public @NotNull Scope getScope() {
        return scope;
    }

    /**
     * Sets where the installer installs its server.
     *
     * @param scope where the installer installs its server.
     */
    public void setScope(@NotNull Scope scope) {
        this.scope = scope;
    }

    /**
     * Returns the message which refuses the installer when the running LSP4IJ is older than the minimum version that it
     * says, as it would misread what it doesn't know, or null otherwise, as for an installer without a minimum (#2090).
     *
     * @return the message which refuses the installer, or null.
     */
    public @Nullable String checkMinLsp4ijVersion() {
        return MinLsp4ijVersion.check(minLsp4ijVersion, "The installer \"" + name + "\"");
    }

    /**
     * Returns true the first time only, so that the start of a server reports once that its installer needs a newer
     * LSP4IJ.
     */
    boolean markNewerLsp4ijReported() {
        return newerLsp4ijReported.compareAndSet(false, true);
    }

    /**
     * Returns whether a task of the installer names a type which no factory of installer tasks knew when the installer was
     * loaded, as one that a plugin which isn't loaded yet brings: the installer lacks that task.
     */
    @ApiStatus.Internal
    public boolean hasUnresolvedTask() {
        return unresolvedTask;
    }

    void markUnresolvedTask() {
        unresolvedTask = true;
    }
}
