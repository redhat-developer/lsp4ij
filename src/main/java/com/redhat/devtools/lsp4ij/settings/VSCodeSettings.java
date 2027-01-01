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
package com.redhat.devtools.lsp4ij.settings;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.intellij.ide.trustedProjects.TrustedProjects;
import com.intellij.notification.Notification;
import com.intellij.notification.NotificationAction;
import com.intellij.notification.NotificationType;
import com.intellij.notification.Notifications;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.components.PersistentStateComponent;
import com.intellij.openapi.components.State;
import com.intellij.openapi.components.Storage;
import com.intellij.openapi.components.StoragePathMacros;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.AsyncFileListener;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.openapi.vfs.newvfs.events.VFileEvent;
import com.intellij.openapi.vfs.newvfs.events.VFileMoveEvent;
import com.intellij.openapi.vfs.newvfs.events.VFilePropertyChangeEvent;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.util.containers.ContainerUtil;
import com.redhat.devtools.lsp4ij.LSPNotificationConstants;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.client.LanguageClientImpl;
import com.redhat.devtools.lsp4ij.launching.UserDefinedLanguageServerStore;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The settings which the {@code .vscode/settings.json} of a project has for its user-defined language servers (#2920).
 * <p>
 * The file is read once a language server asks for its settings, and again when it changes: the language servers whose
 * configuration that changes are told, as after a change of the configuration of the project. It is read only in a
 * trusted project, as a setting can name a program which the language server runs. A language server gets the settings
 * only which its client configuration declares, or else those of the sections which its JSON Schema or its
 * configurations have. The user can turn the file off for the project, which the workspace file of the project
 * ({@code .idea/workspace.xml}) keeps, for this IDE only.
 */
@ApiStatus.Internal
@State(
        name = "LSP4IJVSCodeSettings",
        storages = @Storage(StoragePathMacros.WORKSPACE_FILE)
)
public final class VSCodeSettings implements PersistentStateComponent<VSCodeSettings.UseState>, Disposable {

    /**
     * What a language server gets from the file.
     */
    public enum Use {
        /**
         * The file has no setting for the language server, isn't there, isn't read yet, or the project isn't trusted.
         */
        NONE,
        /**
         * The language server gets the settings which the file has for it.
         */
        USED,
        /**
         * The file has settings for the language server, but the user turned it off for the project.
         */
        TURNED_OFF
    }

    private static final Logger LOGGER = LoggerFactory.getLogger(VSCodeSettings.class);

    private static final String FOLDER_NAME = ".vscode";
    private static final String FILE_NAME = "settings.json";

    private final @NotNull Project project;
    // The folder which has .vscode, or null for a project without one, as the default project
    private final @Nullable Path base;
    // The last settings which could be read of the file, empty if it has none or isn't there, and null until it is read
    private volatile @Nullable JsonObject settings;
    // Whether settings were asked for while the project wasn't trusted, which are given once it is
    private volatile boolean withheld;
    // Whether the IDE knows the file since its first read, which a test waits for
    private volatile boolean refreshed;
    private volatile @NotNull UseState state = new UseState();
    private volatile @Nullable LocalFileSystem.WatchRequest watchRequest;
    // Guarded by this service
    private boolean watched;
    // The last content of the file which wasn't valid, which was logged
    private volatile @Nullable String brokenContent;
    // The sections of each language server, by its id, with what they were read from
    private final Map<String, Sections> sections = new ConcurrentHashMap<>();
    // The settings of the file in the whole configuration which each running language server was sent last, by its
    // client, as a language server can run once per root: empty if there were none. A request of the language server
    // doesn't count, as it can be for one section only
    private final Map<LanguageClientImpl, JsonObject> given = new ConcurrentHashMap<>();
    private final List<Runnable> changeListeners = ContainerUtil.createConcurrentList();

    private record Sections(@Nullable String schema,
                            @Nullable String configuration,
                            @Nullable String projectConfiguration,
                            @NotNull Set<String> names) {
    }

    public VSCodeSettings(@NotNull Project project) {
        this.project = project;
        String basePath = project.isDefault() ? null : project.getBasePath();
        this.base = basePath != null ? Path.of(basePath) : null;
    }

    public static @NotNull VSCodeSettings getInstance(@NotNull Project project) {
        return project.getService(VSCodeSettings.class);
    }

    /**
     * Returns the settings which the given language server gets from the file, and tells the user, once per project,
     * that a language server gets some.
     *
     * @param definition the language server.
     * @return its settings, as the file writes them, or null if it gets none.
     */
    public @Nullable JsonObject getSettingsToSend(@NotNull LanguageServerDefinition definition) {
        JsonObject found = findToSend(definition);
        if (found != null && !state.notified && isConfigurationChanged(definition, null, found)) {
            notifyOnce(definition);
        }
        return found;
    }

    /**
     * Remembers what the language server of the given client gets from the file, right before its whole configuration
     * is created and sent: a change of the file in between is sent twice then, rather than never.
     *
     * @param client the client of a running user-defined language server, until {@link #forget(LanguageClientImpl)}.
     */
    public void beforeConfigurationSent(@NotNull LanguageClientImpl client) {
        // Known also if its settings can't be found, so that a later change is sent to it
        given.putIfAbsent(client, new JsonObject());
        JsonObject found;
        do {
            found = findToSend(client.getServerDefinition());
            given.put(client, found != null ? found : new JsonObject());
            // Again if they changed meanwhile, as tell() compared the record before this one then
        } while (!Objects.equals(found, findToSend(client.getServerDefinition())));
    }

    /**
     * Forgets the given client, whose language server stopped.
     */
    public void forget(@NotNull LanguageClientImpl client) {
        given.remove(client);
    }

    private @Nullable JsonObject findToSend(@NotNull LanguageServerDefinition definition) {
        return !state.turnedOff && canRead() ? find(definition, read()) : null;
    }

    /**
     * Returns what the given language server gets from the file, as far as it is read: {@link #readLater()} reads it.
     * It is nothing too if the configuration of the project replaces all of it.
     */
    public @NotNull Use getUse(@NotNull LanguageServerDefinition definition) {
        // First, as it reads the file of a project which is trusted since
        boolean trusted = canRead();
        JsonObject current = settings;
        if (!trusted || current == null || !isConfigurationChanged(definition, null, find(definition, current))) {
            return Use.NONE;
        }
        return state.turnedOff ? Use.TURNED_OFF : Use.USED;
    }

    /**
     * Reads the file in the background if it isn't yet, and tells the change listeners then.
     */
    public void readLater() {
        if (settings == null && canRead()) {
            ApplicationManager.getApplication().executeOnPooledThread(() -> {
                if (!project.isDisposed()) {
                    read();
                    onUiThread(() -> changeListeners.forEach(Runnable::run));
                }
            });
        }
    }

    /**
     * Uses the file in this project, or no longer, and tells the language servers whose configuration that changes.
     */
    public void setUsed(boolean used) {
        synchronized (this) {
            if (state.turnedOff != used) {
                return;
            }
            state = state.with(!used, state.notified);
        }
        if (used && settings == null) {
            // Nothing read it while it was turned off
            giveLater();
            return;
        }
        tell();
        changeListeners.forEach(Runnable::run);
    }

    /**
     * Tells the language servers whose configuration a change of a client configuration changes, as it can declare the
     * settings of the file which a language server gets.
     */
    public void clientConfigurationChanged() {
        tell();
        changeListeners.forEach(Runnable::run);
    }

    /**
     * Gives the language servers the settings which they didn't get while the project wasn't trusted.
     */
    public void projectTrusted() {
        // Which gives them if some were withheld
        canRead();
    }

    /**
     * Reads the file in the background if it isn't yet, and tells the language servers which don't have its settings.
     */
    private void giveLater() {
        if (!canRead()) {
            return;
        }
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            if (!project.isDisposed()) {
                read();
                onUiThread(() -> {
                    tell();
                    changeListeners.forEach(Runnable::run);
                });
            }
        });
    }

    /**
     * Adds a listener which is told on the event dispatch thread once the file is read or changed, or is turned off or
     * on, until the given parent is disposed.
     */
    public void addChangeListener(@NotNull Runnable listener, @NotNull Disposable parent) {
        changeListeners.add(listener);
        Disposer.register(parent, () -> changeListeners.remove(listener));
    }

    /**
     * Returns true if the project is trusted. Once it is, after settings were asked for while it wasn't, the language
     * servers get them: the IDE doesn't tell that the user trusted a folder in the trusted locations of its settings.
     */
    private boolean canRead() {
        if (base == null || project.isDisposed()) {
            return false;
        }
        if (!TrustedProjects.isProjectTrusted(project)) {
            if (!withheld) {
                LOGGER.debug("The project isn't trusted: {} isn't read", getFile());
            }
            withheld = true;
            // It may change until the project is trusted again
            settings = null;
            return false;
        }
        if (withheld) {
            withheld = false;
            giveLater();
        }
        return true;
    }

    private @Nullable JsonObject find(@NotNull LanguageServerDefinition definition, @NotNull JsonObject from) {
        if (base == null || from.isEmpty() || !(definition instanceof UserDefinedLanguageServerDefinition)) {
            return null;
        }
        var declared = getDeclaredNames(definition);
        JsonObject found = declared != null
                ? VSCodeSettingsJson.rename(from, declared, base.toString())
                : VSCodeSettingsJson.filter(from, getSections(definition), base.toString());
        return found.isEmpty() ? null : found;
    }

    private static @Nullable VSCodeSettingNames getDeclaredNames(@NotNull LanguageServerDefinition definition) {
        return definition instanceof UserDefinedLanguageServerDefinition userDefined
                ? VSCodeSettingNames.of(userDefined.getLanguageServerClientConfiguration())
                : null;
    }

    private @NotNull Set<String> getSections(@NotNull LanguageServerDefinition definition) {
        String id = definition.getId();
        var global = UserDefinedLanguageServerStore.of(definition).getConfigurations().getLanguageServerSettings(id);
        var ofProject = ProjectLanguageServerSettings.getInstance(project).getLanguageServerSettings(id);
        String schema = global != null ? global.getConfigurationSchemaContent() : null;
        String configuration = global != null ? global.getConfigurationContent() : null;
        String projectConfiguration = ofProject != null ? ofProject.getConfigurationContent() : null;
        Sections known = sections.get(id);
        if (known == null || !Objects.equals(known.schema, schema)
                || !Objects.equals(known.configuration, configuration)
                || !Objects.equals(known.projectConfiguration, projectConfiguration)) {
            known = new Sections(schema, configuration, projectConfiguration,
                    VSCodeSettingsJson.getSections(schema, configuration, projectConfiguration));
            sections.put(id, known);
        }
        return known.names;
    }

    /**
     * Returns the settings of the file, which the first call reads from the disk: a language server which starts waits
     * for them.
     */
    private @NotNull JsonObject read() {
        JsonObject current = settings;
        if (current != null) {
            return current;
        }
        synchronized (this) {
            current = settings;
            if (current != null) {
                return current;
            }
            // Before the read: a change after it is read again
            if (!watched) {
                watched = true;
                watch();
            }
            Path file = getFile();
            try {
                current = parse(Files.readString(file, StandardCharsets.UTF_8), false);
            } catch (NoSuchFileException e) {
                LOGGER.debug("No {}", file);
            } catch (IOException e) {
                LOGGER.warn("{} can't be read: its settings aren't used", file, e);
            }
            if (current == null) {
                current = new JsonObject();
            }
            settings = current;
        }
        // The IDE tells the changes of the files only which it knows, or which were looked up when they weren't there
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            if (!project.isDisposed()) {
                refresh();
                readAgain();
                refreshed = true;
            }
        });
        return current;
    }

    @TestOnly
    boolean isRefreshed() {
        return refreshed;
    }

    private @NotNull Path getFile() {
        return Objects.requireNonNull(base).resolve(FOLDER_NAME).resolve(FILE_NAME);
    }

    /**
     * Returns true if the given file is the {@code .vscode/settings.json} of the project.
     */
    public boolean isSettingsFile(@NotNull VirtualFile file) {
        return base != null && FILE_NAME.equals(file.getName()) && file.isInLocalFileSystem()
                && FileUtil.pathsEqual(file.getPath(), FileUtil.toSystemIndependentName(getFile().toString()));
    }

    /**
     * The JSON Schema of the configuration of a language server.
     *
     * @param content  the content of the JSON Schema.
     * @param declared the settings of the file which the language server declares, or null if they are those of the
     *                 sections of the JSON Schema.
     */
    public record ServerSchema(@NotNull String content, @Nullable VSCodeSettingNames declared) {
    }

    /**
     * Returns the JSON Schemas of the configurations of the user-defined language servers, for the completion in the
     * file, with the name of the first language server which has it.
     */
    public @NotNull Map<ServerSchema, String> getSchemas() {
        Map<ServerSchema, String> schemas = new LinkedHashMap<>();
        for (var definition : getUserDefinedServers()) {
            var settings = UserDefinedLanguageServerStore.of(definition).getConfigurations()
                    .getLanguageServerSettings(definition.getId());
            String schema = settings != null ? settings.getConfigurationSchemaContent() : null;
            if (schema != null && !schema.isBlank()) {
                schemas.putIfAbsent(new ServerSchema(schema, getDeclaredNames(definition)),
                        definition.getDisplayName());
            }
        }
        return schemas;
    }

    /**
     * Returns the settings of the given content. Of a broken one, returns those which can still be read, or null if
     * there are none, and logs it once per content.
     *
     * @param inReadAction whether this is called in a read action, which the recovery needs. Without one, a broken
     *                     content gives null, and the read of the IDE which follows recovers its settings and logs it.
     */
    private @Nullable JsonObject parse(@NotNull String content, boolean inReadAction) {
        try {
            return VSCodeSettingsJson.parse(content);
        } catch (JsonParseException e) {
            var recovery = VSCodeSettingsRecovery.getInstance();
            if (recovery != null && !inReadAction) {
                // The first read: the one of the IDE, which follows it, reads what can be read, and logs it
                return null;
            }
            JsonObject recovered = recovery != null ? recovery.recover(project, content) : null;
            if (!content.equals(brokenContent)) {
                brokenContent = content;
                JsonObject current = settings;
                LOGGER.warn("{} isn't valid, {}: {}", getFile(), recovered != null
                        ? "and only those of its settings are used which can still be read"
                        : current == null || current.isEmpty()
                        ? "and its settings aren't used"
                        : "and the language servers keep the settings which they have of it", e.getMessage());
            }
            return recovered;
        }
    }

    private void refresh() {
        var fileSystem = LocalFileSystem.getInstance();
        Path file = getFile();
        VirtualFile virtualFile = fileSystem.refreshAndFindFileByNioFile(file);
        if (virtualFile != null) {
            virtualFile.refresh(false, false);
        }
    }

    private void watch() {
        String filePath = FileUtil.toSystemIndependentName(getFile().toString());
        // Deprecated from IntelliJ 2027.1 for addAsyncFileListenerBackgroundable, which is experimental in 2025.3 and
        // stable in 2026.2 (#2799)
        VirtualFileManager.getInstance().addAsyncFileListener(events -> {
            boolean changed = events.stream().anyMatch(event -> isAbout(event, filePath));
            return !changed ? null : new AsyncFileListener.ChangeApplier() {
                @Override
                public void afterVfsChange() {
                    readAgain();
                }
            };
        }, this);
        // As a project whose base isn't one of its content roots, which the IDE doesn't watch then
        watchRequest = LocalFileSystem.getInstance()
                .addRootToWatch(FileUtil.toSystemIndependentName(getFile().getParent().toString()), true);
    }

    /**
     * Returns true if the given event is about the given file, or a folder which has it.
     */
    private static boolean isAbout(@NotNull VFileEvent event, @NotNull String filePath) {
        if (event instanceof VFileMoveEvent move) {
            return FileUtil.startsWith(filePath, move.getOldPath()) || FileUtil.startsWith(filePath, move.getNewPath());
        }
        if (event instanceof VFilePropertyChangeEvent property) {
            // A rename, whose old and new paths differ
            return !property.getOldPath().equals(property.getNewPath())
                    && (FileUtil.startsWith(filePath, property.getOldPath())
                    || FileUtil.startsWith(filePath, property.getNewPath()));
        }
        return FileUtil.startsWith(filePath, event.getPath());
    }

    /**
     * Reads the file again in the background, as the IDE has it, which writes a file to the disk shortly after it saved
     * it, and tells the language servers whose configuration changed.
     */
    private void readAgain() {
        if (project.isDisposed()) {
            return;
        }
        ReadAction.nonBlocking(this::readFromIde)
                .expireWith(this)
                .coalesceBy(this)
                // Also while the Settings dialog is open, whose hint shows it
                .finishOnUiThread(ModalityState.any(), read -> read.ifPresent(this::changed))
                .submit(AppExecutorUtil.getAppExecutorService());
    }

    private @NotNull Optional<JsonObject> readFromIde() {
        if (!canRead()) {
            return Optional.empty();
        }
        VirtualFile file = LocalFileSystem.getInstance().findFileByNioFile(getFile());
        JsonObject read;
        if (file == null || file.isDirectory()) {
            read = new JsonObject();
        } else {
            try {
                read = parse(VfsUtilCore.loadText(file), true);
            } catch (IOException e) {
                LOGGER.warn("{} can't be read: the language servers keep the settings which they have of it",
                        file.getPath(), e);
                read = null;
            }
        }
        if (read != null) {
            // Here rather than on the event dispatch thread, as a JSON Schema can be large
            getUserDefinedServers().forEach(this::getSections);
        }
        return Optional.ofNullable(read);
    }

    private void changed(@NotNull JsonObject read) {
        if (!canRead() || read.equals(settings)) {
            return;
        }
        settings = read;
        tell();
        changeListeners.forEach(Runnable::run);
    }

    /**
     * Tells the language servers whose configuration isn't the one which they got: a change of another key of the file,
     * or of one which the configuration of the project replaces, tells none.
     */
    private void tell() {
        List<String> changed = given.keySet().stream()
                .filter(this::isOutdated)
                .map(client -> client.getServerDefinition().getId())
                .distinct()
                .toList();
        var projectSettings = ProjectLanguageServerSettings.getInstance(project);
        changed.forEach(projectSettings::tellLanguageClients);
    }

    /**
     * Returns true if the configuration of the language server of the given client isn't the one which it was sent
     * last, as the file, its use, or the sections of the language server changed since.
     */
    public boolean isOutdated(@NotNull LanguageClientImpl client) {
        var definition = client.getServerDefinition();
        JsonObject sent = given.get(client);
        JsonObject current = settings;
        JsonObject found = current != null && !state.turnedOff && canRead() ? find(definition, current) : null;
        return isConfigurationChanged(definition, sent != null && !sent.isEmpty() ? sent : null, found);
    }

    private boolean isConfigurationChanged(@NotNull LanguageServerDefinition definition,
                                           @Nullable JsonObject before,
                                           @Nullable JsonObject after) {
        return !Objects.equals(before, after)
                && !Objects.equals(merge(definition, before), merge(definition, after));
    }

    private @Nullable JsonElement merge(@NotNull LanguageServerDefinition definition, @Nullable JsonObject found) {
        return LanguageServerConfigurations.merge(definition, project, found);
    }

    private @NotNull List<LanguageServerDefinition> getUserDefinedServers() {
        return LanguageServersRegistry.getInstance().getServerDefinitions(project).stream()
                .filter(UserDefinedLanguageServerDefinition.class::isInstance)
                .toList();
    }

    private void notifyOnce(@NotNull LanguageServerDefinition definition) {
        synchronized (this) {
            if (state.notified) {
                return;
            }
            state = state.with(state.turnedOff, true);
        }
        var notification = new Notification(LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID,
                LanguageServerBundle.message("language.server.vscode.settings.notification.title"),
                LanguageServerBundle.message("language.server.vscode.settings.notification",
                        StringUtil.escapeXmlEntities(definition.getDisplayName())),
                NotificationType.INFORMATION);
        notification.addAction(NotificationAction.createSimple(
                LanguageServerBundle.message("language.server.vscode.settings.notification.open"), this::openFile));
        notification.addAction(NotificationAction.createSimpleExpiring(
                LanguageServerBundle.message("language.server.vscode.settings.notification.turn.off"),
                () -> setUsed(false)));
        Notifications.Bus.notify(notification, project);
    }

    private void openFile() {
        VirtualFile file = base != null ? LocalFileSystem.getInstance().findFileByNioFile(getFile()) : null;
        if (file != null) {
            new OpenFileDescriptor(project, file).navigate(true);
        }
    }

    private void onUiThread(@NotNull Runnable runnable) {
        ApplicationManager.getApplication().invokeLater(runnable, ModalityState.any(), project.getDisposed());
    }

    @Override
    public @NotNull UseState getState() {
        return state;
    }

    @Override
    public synchronized void loadState(@NotNull UseState state) {
        this.state = state.with(state.turnedOff, state.notified);
    }

    @Override
    public void dispose() {
        var request = watchRequest;
        if (request != null) {
            LocalFileSystem.getInstance().removeWatchedRoot(request);
        }
        changeListeners.clear();
    }

    /**
     * The saved form of what the user chose, which is never changed: each change replaces it.
     */
    public static final class UseState {

        /**
         * Whether the user turned the file off for the project.
         */
        public boolean turnedOff;

        /**
         * Whether the user was told that a language server gets settings from the file.
         */
        public boolean notified;

        private @NotNull UseState with(boolean turnedOff, boolean notified) {
            var changed = new UseState();
            changed.turnedOff = turnedOff;
            changed.notified = notified;
            return changed;
        }
    }
}
