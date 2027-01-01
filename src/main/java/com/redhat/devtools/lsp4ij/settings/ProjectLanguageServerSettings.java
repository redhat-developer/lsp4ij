/*******************************************************************************
 * Copyright (c) 2025 Red Hat Inc. and others.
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
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.intellij.ide.nls.NlsMessages;
import com.intellij.notification.Notification;
import com.intellij.notification.NotificationAction;
import com.intellij.notification.NotificationType;
import com.intellij.notification.Notifications;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.PathMacroManager;
import com.intellij.openapi.components.State;
import com.intellij.openapi.components.Storage;
import com.intellij.openapi.options.ShowSettingsUtil;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.text.StringUtil;
import com.redhat.devtools.lsp4ij.client.SettingsLanguageListener;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.ServerMessageHandler;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import com.redhat.devtools.lsp4ij.project.ProjectLanguageServers;
import com.redhat.devtools.lsp4ij.project.ProjectServersLoader;
import com.redhat.devtools.lsp4ij.project.ProjectServersLoader.LoadState;
import com.redhat.devtools.lsp4ij.project.ProjectUserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinitionListener;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.settings.ServerReferenceChoices.Kind;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.VisibleForTesting;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.EOFException;
import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static com.redhat.devtools.lsp4ij.settings.LanguageServerView.isEquals;

/**
 * Language server settings for a given Language server definition stored in Project scope, in
 * {@code .idea/LanguageServersSettings.xml}, which a team that commits {@code .idea} shares.
 * <p>
 * The settings are kept by the id of the language server. A user-defined language server has a random id, which differs
 * in each IDE: its settings store the id of its template and its name too, which find it in another IDE
 * ({@link ServerReference}), where they apply to the language server which they resolve to, which has no settings of
 * its own (#2587), and so do the settings of a language server which was removed in this IDE, which apply to one
 * created again from its template or with its name. They keep the id which they are stored with: the shared file which
 * stored the id of this IDE would change with each commit of another IDE. Settings which several language servers
 * match apply to none of them, until the user chooses one in the notification which tells it, which the workspace
 * keeps ({@link ServerReferenceChoices}).
 *
 * <ul>
 *     <li>Configuration of the project, merged over the configuration of all projects</li>
 *     <li>Debug port</li>
 *     <li>Suspend and wait for a debugger</li>
 *     <li>Trace LSP requests/responses/notifications</li>
 * </ul>
 */
@State(
        name = "LanguageServerSettingsState",
        storages = @Storage("LanguageServersSettings.xml")
)
public class ProjectLanguageServerSettings extends LanguageServerSettings implements Disposable {

    // The characters, besides whitespace and a separator, which can't continue the name of a file or a directory in
    // the way the others do: quotes, and the punctuation which separates paths in a list, a command or JSON
    private static final String NOT_NAME_CHARACTERS = "\"':;,=()[]{}<>|";
    // The characters, besides whitespace, after which a separator starts a path of its own, as in a list of paths or a
    // command, rather than ends the name of a directory, as in "/x/app copy/lib" or "/Users/me's/cache" (#2776)
    private static final String BEFORE_A_PATH = "\"'=:;,|([{<>";
    // A Windows path, as IntelliJ expands its macros there, as C:/Users/me
    private static final Pattern WINDOWS_DRIVE = Pattern.compile("[A-Za-z]:/");
    private static final String PROJECT_DIR_MACRO = "$PROJECT_DIR$";
    private static final String USER_HOME_MACRO = "$USER_HOME$";

    private static final Logger LOGGER = LoggerFactory.getLogger(ProjectLanguageServerSettings.class);

    private final @NotNull Project project;
    private final @NotNull Supplier<CompletableFuture<LoadState>> serversLoaded;
    // Set once IntelliJ has loaded the settings when the project opens: a later load comes from a change of the file
    private volatile boolean initialized;
    // The language servers whose configuration was told to be left out, until it is read again
    private final Set<String> notifiedLeftOut = ConcurrentHashMap.newKeySet();
    // The ids which the settings are stored with, which a read of a language server without settings of its own looks
    // through, from any thread, for settings which another IDE stored for it (#2587): copied after each change
    private volatile @NotNull List<String> storedIds = List.of();
    // The ids of the settings which several language servers match, which were told once
    private final Set<String> notifiedAmbiguous = ConcurrentHashMap.newKeySet();
    // The notifications which tell them, by those ids, which expire once a language server of the project has the id
    private final Map<String, Notification> ambiguousNotifications = new ConcurrentHashMap<>();
    // The language servers which several stored settings apply to, which were logged once
    private final Set<String> loggedSeveralSettings = ConcurrentHashMap.newKeySet();
    // The template and the name of each user-defined language server of the project as it was added, or last renamed
    // or given another template, which the settings of another IDE may have found it by before its next change (#2588).
    // By the language server, which has the equality of its identity
    private final Map<LanguageServerDefinition, ServerReference> seenReferences = new ConcurrentHashMap<>();
    // Tells the language servers which settings that another IDE stored apply to, or applied to, once a user-defined
    // language server is added, removed, renamed, or given another template, as a pull of the folder of a language
    // server of the project gives it: registered once the settings are loaded (#2587)
    private final LanguageServerDefinitionListener userDefinedServersListener = new LanguageServerDefinitionListener() {
        @Override
        public void handleAdded(@NotNull LanguageServerAddedEvent event) {
            see(event.serverDefinitions);
            tellLanguageServersOfSettingsOfAnotherIde(event.serverDefinitions, false);
        }

        @Override
        public void handleRemoved(@NotNull LanguageServerRemovedEvent event) {
            event.serverDefinitions.forEach(seenReferences::remove);
            tellLanguageServersOfSettingsOfAnotherIde(event.serverDefinitions, false);
        }

        @Override
        public void handleChanged(@NotNull LanguageServerChangedEvent event) {
            if (event.nameChanged || event.templateIdChanged) {
                // The name or the template which it had, which settings may have found it by
                tellLanguageServersOfReferenceChange(event.serverDefinition);
            }
        }
    };

    // Tells the language servers of the project whose settings change once a language server which the project shares
    // is added or removed (#2588): its id, which the settings may be stored with, may be the one of settings which
    // applied to another language server until then, by its template or its name, or the one of a language server of
    // the IDE which it replaces
    private final LanguageServerDefinitionListener projectServersListener = new LanguageServerDefinitionListener() {
        @Override
        public void handleAdded(@NotNull LanguageServerAddedEvent event) {
            see(event.serverDefinitions);
            tellLanguageServersOfProjectServers(event.serverDefinitions, true);
        }

        @Override
        public void handleRemoved(@NotNull LanguageServerRemovedEvent event) {
            event.serverDefinitions.forEach(seenReferences::remove);
            tellLanguageServersOfProjectServers(event.serverDefinitions, false);
        }

        @Override
        public void handleChanged(@NotNull LanguageServerChangedEvent event) {
            userDefinedServersListener.handleChanged(event);
        }
    };

    /**
     * Creates the settings of the given project, as IntelliJ does for its service.
     *
     * @param project the project whose path macros, such as {@code $PROJECT_DIR$}, the configuration keeps.
     */
    public ProjectLanguageServerSettings(@NotNull Project project) {
        this(project, () -> ProjectServersLoader.getInstance(project).whenLoaded());
    }

    /**
     * @param serversLoaded returns the load of the language servers of the project, which the settings wait for: a test
     *                      ends it itself, as the tests share a project, whose load an earlier one may have cancelled.
     */
    @VisibleForTesting
    ProjectLanguageServerSettings(@NotNull Project project,
                                  @NotNull Supplier<CompletableFuture<LoadState>> serversLoaded) {
        this.project = project;
        this.serversLoaded = serversLoaded;
    }

    public static ProjectLanguageServerSettings getInstance(@NotNull Project project) {
        return project.getService(ProjectLanguageServerSettings.class);
    }

    @Override
    public void loadState(@NotNull MyState state) {
        // The storage of the project expanded the path macros of the configuration of the project, as its
        // $PROJECT_DIR$, anywhere in its JSON, but only collapses a path which starts a value when it saves it: the
        // configuration shows, and is saved in the shared file, with its macros rather than with the paths of this
        // computer, as the command of a user-defined language server is (#2384)
        state.myState.values().forEach(settings -> {
            String content = settings.getConfigurationContent();
            if (content != null) {
                settings.setConfigurationContent(collapsePathMacros(content));
            }
        });
        rememberLanguageServers(state);
        if (!initialized) {
            super.loadState(state);
            storedIds = List.copyOf(state.myState.keySet());
            return;
        }
        // Loaded again, after a change of the shared file, as a pull from version control: the language servers whose
        // configuration changed are told, as after Apply
        var beforeState = getState();
        Map<String, LanguageServerDefinitionSettings> beforeSettings = beforeState != null
                ? new HashMap<>(beforeState.myState)
                : Map.of();
        Map<String, String> before = getConfigurationContents(beforeState);
        super.loadState(state);
        storedIds = List.copyOf(state.myState.keySet());
        Map<String, String> after = getConfigurationContents(state);
        Set<String> storedIdsOfChanges = new HashSet<>(before.keySet());
        storedIdsOfChanges.addAll(after.keySet());
        // Settings which store another template or another name, with the same configuration, may apply to another
        // language server now, which gets their configuration as the one which they applied to loses it
        storedIdsOfChanges.removeIf(id -> isEquals(before.get(id), after.get(id))
                && isSameServer(beforeSettings.get(id), state.myState.get(id)));
        // The language servers of this IDE which each applied to and applies to, which may have other ids (#2587)
        Set<String> languageServerIds = new HashSet<>();
        for (String storedId : storedIdsOfChanges) {
            Stream.of(beforeSettings.get(storedId), state.myState.get(storedId))
                    .filter(Objects::nonNull)
                    .forEach(settings -> languageServerIds.add(toLanguageServerId(storedId, settings)));
        }
        if (!languageServerIds.isEmpty()) {
            // Not on the thread of the storage, as Apply tells its listeners on the event dispatch thread
            ApplicationManager.getApplication().invokeLater(() -> languageServerIds.forEach(this::fireConfigurationChanged),
                    project.getDisposed());
        }
    }

    @Override
    public void initializeComponent() {
        if (!initialized) {
            initialized = true;
            LanguageServersRegistry.getInstance().addLanguageServerDefinitionListener(userDefinedServersListener);
            if (!project.isDefault()) {
                ProjectLanguageServers.getInstance(project).addLanguageServerDefinitionListener(projectServersListener);
            }
            // Those which the listeners didn't hear of, which were there already
            see(LanguageServersRegistry.getInstance().getServerDefinitions(project));
        }
    }

    @Override
    public void dispose() {
        LanguageServersRegistry.getInstance().removeLanguageServerDefinitionListener(userDefinedServersListener);
        var projectServers = ProjectLanguageServers.getInstanceIfCreated(project);
        if (projectServers != null) {
            projectServers.removeLanguageServerDefinitionListener(projectServersListener);
        }
    }

    /**
     * Tells the given language servers, which were added to the project or removed from it, and the language servers
     * whose settings that changes, that their settings may have changed: each of the stored settings is resolved among
     * the language servers of the project before and after the change, and the language servers which it applied to
     * and applies to are told if they differ. The others aren't told, as a language server which is told gets its
     * configuration again, or restarts (#2588). A language server of the project which replaces one of the IDE comes
     * with two events, the removal of the one of the IDE and its addition, and so does its removal: the event of the
     * language server of the project compares the language servers of the project before the two and after them, and
     * the event of the language server of the IDE compares nothing, so that no settings resolve among the language
     * servers between the two, which the project never has.
     *
     * @param servers the language servers which were added or removed.
     * @param added   true if they were added, and false if they were removed.
     */
    private void tellLanguageServersOfProjectServers(@NotNull Collection<LanguageServerDefinition> servers,
                                                     boolean added) {
        if (project.isDisposed()) {
            return;
        }
        if (added) {
            resolveStoredIdsOf(servers);
        }
        var registry = LanguageServersRegistry.getInstance();
        Map<String, LanguageServerDefinition> after = new HashMap<>();
        registry.getServerDefinitions(project).forEach(server -> after.put(server.getId(), server));
        Map<String, LanguageServerDefinition> before = new HashMap<>(after);
        for (var server : servers) {
            if (!(server instanceof ProjectUserDefinedLanguageServerDefinition)) {
                // A language server of the IDE which a language server of the project replaces, or no longer replaces,
                // which the event of that one compares
                continue;
            }
            String id = server.getId();
            if (added) {
                // Instead of the language server of the IDE which it replaces, if any, whose removal came first
                var shadowed = registry.getServerDefinition(id);
                if (shadowed != null) {
                    before.put(id, shadowed);
                } else {
                    before.remove(id, server);
                }
            } else {
                // Instead of the language server of the IDE which comes back, if any, which is added next
                before.put(id, server);
            }
        }
        Set<String> languageServerIds = new HashSet<>();
        servers.forEach(server -> languageServerIds.add(server.getId()));
        for (String storedId : storedIds) {
            var settings = super.getLanguageServerSettings(storedId);
            if (settings == null) {
                continue;
            }
            var appliedTo = resolve(storedId, settings, before).server();
            var appliesTo = resolve(storedId, settings, after).server();
            if (appliedTo != appliesTo) {
                Stream.of(appliedTo, appliesTo)
                        .filter(Objects::nonNull)
                        .forEach(server -> languageServerIds.add(server.getId()));
            }
        }
        ApplicationManager.getApplication().invokeLater(() -> languageServerIds.forEach(this::fireConfigurationChanged),
                project.getDisposed());
    }

    /**
     * Resolves again the settings stored with the id of each of the given language servers of the project, which were
     * just added, as the language servers of a project load once the project has opened, after its settings (#2588):
     * until then, they were settings which another IDE stored, and now they are those of a language server of this
     * project, which they apply to by their id. The notification which told that they match several language servers,
     * if any, expires. They stay as they are stored, without the template and the name of the language server, which
     * {@link #rememberLanguageServer} gives the settings of a language server of the IDE: the id of a language server of
     * the project is the same in every clone which loads it, and the shared file would otherwise change, and resolve to
     * a language server of the IDE of that template or name in a clone which doesn't load it.
     */
    private void resolveStoredIdsOf(@NotNull Collection<LanguageServerDefinition> servers) {
        for (var server : servers) {
            if (!(server instanceof ProjectUserDefinedLanguageServerDefinition projectServer)) {
                continue;
            }
            // Told again if they match several language servers once this one is removed
            expireAmbiguous(projectServer.getId());
        }
    }

    /**
     * Expires the notification that the settings stored with the given id match several language servers, if any, which
     * tells them again if they match several once more.
     */
    private void expireAmbiguous(@NotNull String storedId) {
        var ambiguous = ambiguousNotifications.remove(storedId);
        if (ambiguous != null) {
            ambiguous.expire();
        }
        notifiedAmbiguous.remove(storedId);
    }

    /**
     * Keeps the given user-defined language servers' templates and names, as they are now, which the settings of
     * another IDE may have found them by before their next change.
     */
    private void see(@NotNull Collection<LanguageServerDefinition> servers) {
        servers.stream()
                .filter(UserDefinedLanguageServerDefinition.class::isInstance)
                .forEach(server -> seenReferences.put(server, referenceOf(server)));
    }

    /**
     * Tells the language servers which the settings that another IDE stored applied to and apply to, if they differ, as
     * the given user-defined language server was renamed or given another template, as a pull of its folder gives it:
     * each of those settings is resolved with the template and the name which it had before, and with those which it
     * has now. A language server which they apply to before and after alike isn't told, as one which is told gets its
     * configuration again, or restarts (#2588). The notification which told that they match several language servers
     * expires once they match one or none, and settings which match several once the change, and didn't before, tell
     * the choice among them at once. Without the template and the name which it had, as for a language server of the
     * IDE which one of the project replaces, the language servers of all such settings are told. As a later load of the
     * settings tells them, on the event dispatch thread, as Apply does.
     *
     * @param server the language server which was renamed or given another template.
     */
    private void tellLanguageServersOfReferenceChange(@NotNull LanguageServerDefinition server) {
        if (!(server instanceof UserDefinedLanguageServerDefinition) || project.isDisposed()) {
            return;
        }
        var before = seenReferences.put(server, referenceOf(server));
        if (before == null) {
            tellLanguageServersOfSettingsOfAnotherIde(List.of(server), true);
            return;
        }
        var registry = LanguageServersRegistry.getInstance();
        Set<String> languageServerIds = new HashSet<>();
        for (String storedId : storedIds) {
            var settings = registry.getServerDefinition(project, storedId) == null
                    ? super.getLanguageServerSettings(storedId)
                    : null;
            if (settings == null) {
                continue;
            }
            var resolutionBefore = resolve(storedId, settings, id -> registry.getServerDefinition(project, id),
                    () -> registry.getServerDefinitions(project),
                    other -> other == server ? before : referenceOf(other));
            var appliedTo = resolutionBefore.server();
            var resolution = resolve(storedId, settings);
            var appliesTo = resolution.server();
            if (appliedTo != appliesTo) {
                Stream.of(appliedTo, appliesTo)
                        .filter(Objects::nonNull)
                        .forEach(applied -> languageServerIds.add(applied.getId()));
            }
            if (!resolution.isAmbiguous()) {
                expireAmbiguous(storedId);
            } else if (!resolutionBefore.isAmbiguous()) {
                // The choice among those which they match now is told at once, without telling them, rather than once
                // one of them asks for its settings, as the one which they applied to may be none of them
                notifyAmbiguous(storedId, settings, resolution.candidates());
            }
        }
        if (!languageServerIds.isEmpty()) {
            ApplicationManager.getApplication().invokeLater(
                    () -> languageServerIds.forEach(this::fireConfigurationChanged), project.getDisposed());
        }
    }

    /**
     * Tells the language servers which settings that another IDE stored apply to, the given ones, and the others which
     * they match by their template or their name, which they may have applied to, as the given user-defined language
     * servers were added, removed, renamed or given another template: such a change makes them apply to another
     * language server, or to none, as when it makes two of them match, or when one of their template is added while
     * they applied to one of their name (#2587). The notification which told that settings match several language
     * servers expires once they match one or none. As a later load of the settings tells them, on the event dispatch
     * thread, as Apply does.
     *
     * @param servers     the language servers which were added, removed, renamed or given another template.
     * @param anySettings true to tell the language servers of all such settings, and not only of those which the given
     *                    language servers match by their template or their name, or which the user chose them for, as
     *                    for a language server renamed or given another template whose name and template before aren't
     *                    known.
     */
    private void tellLanguageServersOfSettingsOfAnotherIde(@NotNull Collection<LanguageServerDefinition> servers,
                                                           boolean anySettings) {
        var changed = servers.stream()
                .filter(UserDefinedLanguageServerDefinition.class::isInstance)
                .map(ProjectLanguageServerSettings::referenceOf)
                .toList();
        if (changed.isEmpty() || project.isDisposed()) {
            return;
        }
        var registry = LanguageServersRegistry.getInstance();
        var choices = ServerReferenceChoices.getInstance(project);
        Set<String> languageServerIds = new HashSet<>();
        for (String storedId : storedIds) {
            var settings = registry.getServerDefinition(project, storedId) == null
                    ? super.getLanguageServerSettings(storedId)
                    : null;
            if (settings == null) {
                continue;
            }
            // Or the one which the user chose for them, which they apply to though it was renamed since
            String chosenId = choices.getChosenId(Kind.LANGUAGE_SERVER, storedId);
            if (!anySettings && changed.stream().noneMatch(server -> isMatchedBy(settings, server)
                    || server.id().equals(chosenId))) {
                continue;
            }
            var resolution = resolve(storedId, settings);
            if (!resolution.isAmbiguous()) {
                // A choice from the notification that they matched several would take them from the one they match
                expireAmbiguous(storedId);
            }
            Stream.concat(Stream.ofNullable(resolution.server()), resolution.candidates().stream())
                    .forEach(server -> languageServerIds.add(server.getId()));
            // And all those which they match by their template or by their name, whichever they applied to before: a
            // language server which they found by its name no longer gets them once one of their template is added
            registry.getServerDefinitions(project).stream()
                    .filter(UserDefinedLanguageServerDefinition.class::isInstance)
                    .filter(server -> isMatchedBy(settings, referenceOf(server)))
                    .forEach(server -> languageServerIds.add(server.getId()));
            // Those which were added or renamed, which they may have applied to, but not those which were removed
            changed.stream()
                    .map(ServerReference::id)
                    .filter(id -> registry.getServerDefinition(project, id) != null)
                    .forEach(languageServerIds::add);
        }
        if (!languageServerIds.isEmpty()) {
            ApplicationManager.getApplication().invokeLater(() -> languageServerIds.forEach(this::fireConfigurationChanged),
                    project.getDisposed());
        }
    }

    /**
     * Returns true if the given settings, which another IDE stored, find the given user-defined language server by its
     * template or by its name, as {@link ServerReference} does.
     */
    private static boolean isMatchedBy(@NotNull LanguageServerDefinitionSettings settings,
                                       @NotNull ServerReference server) {
        String templateId = settings.getServerTemplateId();
        String name = settings.getServerName();
        return StringUtils.isNotBlank(templateId) && templateId.equals(server.templateId())
                || StringUtils.isNotBlank(name) && server.name() != null && name.trim().equals(server.name().trim());
    }

    /**
     * Returns the settings of the given language server in this project: those stored with its id, and else, for a
     * user-defined language server, those which another IDE, where it has another id, stored for it, as a shared file
     * does (#2587). Settings which several language servers match apply to none of them, which a notification tells
     * once, with the choice of the one which they apply to; when several stored settings apply to the language server,
     * none does, which the log says once.
     *
     * @param languageServerId the language server id.
     * @return the settings of the language server, or null if it has none.
     */
    @Override
    public @Nullable LanguageServerDefinitionSettings getLanguageServerSettings(String languageServerId) {
        var settings = super.getLanguageServerSettings(languageServerId);
        if (settings != null || languageServerId == null) {
            return settings;
        }
        String storedId = findStoredIdOf(languageServerId);
        return storedId != null ? super.getLanguageServerSettings(storedId) : null;
    }

    /**
     * Updates the settings of the given language server, as {@link LanguageServerSettings} does: those which another
     * IDE stored for it, if it has none of its own ({@link #getLanguageServerSettings(String)}), keep the id which they
     * are stored with. The settings stored with the id of a user-defined language server of this IDE store the id of
     * its template and its name too, which find it in another IDE, and those of a language server of the project don't,
     * as its id is the same in every clone which loads it (#2588).
     */
    @Override
    public @Nullable LanguageServerSettingsListener.LanguageServerSettingsChangedEvent updateSettings(
            @NotNull String languageServerId,
            @NotNull LanguageServerDefinitionSettings newSettings,
            boolean notify) {
        var event = super.updateSettings(languageServerId, newSettings, notify);
        var own = super.getLanguageServerSettings(languageServerId);
        if (own != null && unlessOfTheProject(LanguageServersRegistry.getInstance().getServerDefinition(project,
                languageServerId)) instanceof UserDefinedLanguageServerDefinition server) {
            rememberLanguageServer(own, server);
        }
        var state = getState();
        if (state != null) {
            storedIds = List.copyOf(state.myState.keySet());
        }
        return event;
    }

    /**
     * Gives the settings stored with the id of a user-defined language server of this IDE which store neither the id of
     * its template nor its name, as an earlier LSP4IJ saved them, those of the language server: the next save of the
     * project writes them, and another IDE finds the language server by them, without the user applying its settings
     * first. The settings stored with another id, as another IDE stored them, stay as they are, and so do those which
     * store a template or a name already, which a save of their settings in this IDE updates. Not before the language
     * servers of the project are loaded, nor in a project which isn't trusted, which doesn't load them: the id of one
     * of them, which a language server of the IDE has too, as one copied to the project, would otherwise give the
     * settings, which the project shares, the template and the name of the language server of the IDE (#2588).
     */
    private void rememberLanguageServers(@NotNull MyState state) {
        CompletableFuture<LoadState> loaded = serversLoaded.get();
        if (loaded.isDone()) {
            if (!loaded.isCompletedExceptionally() && loaded.join() != LoadState.NOT_TRUSTED) {
                rememberLanguageServersNow(state);
            }
            return;
        }
        loaded.thenAccept(loadState -> {
            if (loadState != LoadState.NOT_TRUSTED) {
                // The settings as they are once the language servers of the project are loaded, which a load of the
                // shared file may have replaced since
                ApplicationManager.getApplication().invokeLater(() -> {
                    var current = getState();
                    if (current != null) {
                        rememberLanguageServersNow(current);
                    }
                }, project.getDisposed());
            }
        });
    }

    private void rememberLanguageServersNow(@NotNull MyState state) {
        var registry = LanguageServersRegistry.getInstance();
        state.myState.forEach((id, settings) -> {
            if (StringUtils.isBlank(settings.getServerTemplateId()) && StringUtils.isBlank(settings.getServerName())
                    && unlessOfTheProject(registry.getServerDefinition(project, id))
                    instanceof UserDefinedLanguageServerDefinition server) {
                rememberLanguageServer(settings, server);
            }
        });
    }

    /**
     * Returns the given language server, unless it is one of the project, which the stored settings find by its id in
     * every clone which loads it, without its template and its name (#2588).
     */
    private static @Nullable LanguageServerDefinition unlessOfTheProject(@Nullable LanguageServerDefinition server) {
        return server instanceof ProjectUserDefinedLanguageServerDefinition ? null : server;
    }

    /**
     * Stores in the given settings what finds their user-defined language server in another IDE, where its id differs:
     * the id of its template and its name.
     */
    private static void rememberLanguageServer(@NotNull LanguageServerDefinitionSettings settings,
                                               @NotNull UserDefinedLanguageServerDefinition server) {
        var reference = referenceOf(server);
        settings.setServerTemplateId(reference.templateId());
        settings.setServerName(reference.name());
    }

    /**
     * Returns the id which the settings which apply to the given user-defined language server, which has none of its
     * own, are stored with: the settings which another IDE stored, with an id which is none of this IDE, which resolve
     * to it.
     */
    private @Nullable String findStoredIdOf(@NotNull String languageServerId) {
        var registry = LanguageServersRegistry.getInstance();
        if (!(registry.getServerDefinition(project, languageServerId) instanceof UserDefinedLanguageServerDefinition)) {
            // The id of the language server of a plugin is the same in every IDE
            return null;
        }
        List<String> found = new ArrayList<>();
        for (String storedId : storedIds) {
            var settings = registry.getServerDefinition(project, storedId) == null
                    ? super.getLanguageServerSettings(storedId)
                    : null;
            if (settings == null) {
                // The settings of a language server of this IDE
                continue;
            }
            var resolution = resolve(storedId, settings);
            if (resolution.server() != null) {
                if (languageServerId.equals(resolution.server().getId())) {
                    found.add(storedId);
                }
            } else if (resolution.isAmbiguous() && resolution.candidates().stream()
                    .anyMatch(candidate -> languageServerId.equals(candidate.getId()))) {
                notifyAmbiguous(storedId, settings, resolution.candidates());
            }
        }
        if (found.size() > 1) {
            if (loggedSeveralSettings.add(languageServerId)) {
                LOGGER.warn("The settings of the project '{}' have several entries for the language server '{}', "
                                + "which other IDEs stored with the ids {}: none applies",
                        project.getName(), languageServerId, found);
            }
            return null;
        }
        return found.isEmpty() ? null : found.get(0);
    }

    /**
     * Returns the id of the language server of this IDE which the given settings, stored with the given id, apply to:
     * the one which they resolve to, which may have another id, and else the one of the id which they are stored with.
     */
    private @NotNull String toLanguageServerId(@NotNull String storedId,
                                               @Nullable LanguageServerDefinitionSettings settings) {
        if (settings == null || LanguageServersRegistry.getInstance().getServerDefinition(project, storedId) != null) {
            return storedId;
        }
        var server = resolve(storedId, settings).server();
        return server != null ? server.getId() : storedId;
    }

    /**
     * Resolves the language server which the given settings, stored with the given id, apply to, as
     * {@link ServerReference} says.
     */
    private @NotNull ServerReference.Resolution<LanguageServerDefinition> resolve(
            @NotNull String storedId,
            @NotNull LanguageServerDefinitionSettings settings) {
        var registry = LanguageServersRegistry.getInstance();
        return resolve(storedId, settings, id -> registry.getServerDefinition(project, id),
                () -> registry.getServerDefinitions(project), ProjectLanguageServerSettings::referenceOf);
    }

    /**
     * Resolves the language server which the given settings, stored with the given id, apply to among the given
     * language servers, by their ids, as the project has them before or after a change.
     */
    private @NotNull ServerReference.Resolution<LanguageServerDefinition> resolve(
            @NotNull String storedId,
            @NotNull LanguageServerDefinitionSettings settings,
            @NotNull Map<String, LanguageServerDefinition> servers) {
        return resolve(storedId, settings, servers::get, servers::values, ProjectLanguageServerSettings::referenceOf);
    }

    /**
     * Resolves the language server which the given settings, stored with the given id, apply to among the given
     * language servers, each with the given template and name, as they are now, or as one of them was before a change.
     */
    private @NotNull ServerReference.Resolution<LanguageServerDefinition> resolve(
            @NotNull String storedId,
            @NotNull LanguageServerDefinitionSettings settings,
            @NotNull Function<String, LanguageServerDefinition> findById,
            @NotNull Supplier<Collection<LanguageServerDefinition>> servers,
            @NotNull Function<LanguageServerDefinition, ServerReference> referenceOf) {
        var reference = new ServerReference(storedId, settings.getServerTemplateId(), settings.getServerName());
        return reference.resolve(new ServerReference.Servers<>() {
            @Override
            public @Nullable LanguageServerDefinition findById(@NotNull String id) {
                return findById.apply(id);
            }

            @Override
            public @Nullable String getChosenId(@NotNull String id) {
                return project.isDisposed()
                        ? null
                        : ServerReferenceChoices.getInstance(project).getChosenId(Kind.LANGUAGE_SERVER, id);
            }

            @Override
            public @NotNull Collection<LanguageServerDefinition> getUserDefined() {
                return servers.get().stream()
                        .filter(UserDefinedLanguageServerDefinition.class::isInstance)
                        .toList();
            }

            @Override
            public @NotNull ServerReference getReference(@NotNull LanguageServerDefinition server) {
                return referenceOf.apply(server);
            }
        });
    }

    private static @NotNull ServerReference referenceOf(@NotNull LanguageServerDefinition server) {
        return new ServerReference(server.getId(),
                server instanceof UserDefinedLanguageServerDefinition userDefined ? userDefined.getTemplateId() : null,
                server.getDisplayName());
    }

    /**
     * Tells once that the given settings, which another IDE stored, match several language servers, and apply to none
     * of them, with an action for each, which makes them apply to it in this IDE.
     */
    private void notifyAmbiguous(@NotNull String storedId,
                                 @NotNull LanguageServerDefinitionSettings settings,
                                 @NotNull List<LanguageServerDefinition> candidates) {
        if (project.isDisposed() || project.isDefault() || !notifiedAmbiguous.add(storedId)) {
            return;
        }
        String name = StringUtils.isNotBlank(settings.getServerName()) ? settings.getServerName() : storedId;
        LOGGER.warn("The settings of the project '{}' for the language server '{}' ({}), which another IDE stored, "
                        + "match several language servers, and apply to none of them: {}",
                project.getName(), name, storedId, candidates.stream().map(LanguageServerDefinition::getId).toList());
        String names = candidates.stream()
                .map(candidate -> LanguageServerBundle.message("language.server.project.settings.ambiguous.candidate",
                        StringUtil.escapeXmlEntities(candidate.getDisplayName())))
                .collect(NlsMessages.joiningAnd());
        var notification = new Notification(ServerMessageHandler.LSP_WINDOW_SHOW_MESSAGE_GROUP_ID,
                LanguageServerBundle.message("language.server.project.settings.ambiguous.title", name),
                LanguageServerBundle.message("language.server.project.settings.ambiguous.notification",
                        StringUtil.escapeXmlEntities(name), names),
                NotificationType.WARNING);
        for (var candidate : candidates) {
            notification.addAction(NotificationAction.createSimpleExpiring(
                    LanguageServerBundle.message("language.server.project.settings.ambiguous.choose",
                            candidate.getDisplayName()),
                    () -> choose(storedId, candidate)));
        }
        ambiguousNotifications.put(storedId, notification);
        notification.whenExpired(() -> ambiguousNotifications.remove(storedId, notification));
        Notifications.Bus.notify(notification, project);
    }

    /**
     * Makes the settings stored with the given id apply to the given language server in this IDE, which the workspace
     * of the project keeps, and tells it, as after Apply. Only if they still match several language servers, which it
     * is one of: a change since the notification which offered it, as a pull which gave one of them another template,
     * may have left them one, which the choice would take them from. The notification is then told again among those
     * which they match now, if several.
     *
     * @param storedId the id which the settings are stored with.
     * @param server   the language server which the user chose.
     */
    void choose(@NotNull String storedId, @NotNull LanguageServerDefinition server) {
        if (project.isDisposed()) {
            return;
        }
        var settings = LanguageServersRegistry.getInstance().getServerDefinition(project, storedId) == null
                ? super.getLanguageServerSettings(storedId)
                : null;
        var resolution = settings != null ? resolve(storedId, settings) : null;
        if (resolution == null || !resolution.isAmbiguous()
                || resolution.candidates().stream().noneMatch(candidate -> candidate.getId().equals(server.getId()))) {
            LOGGER.info("The settings of the project '{}' stored with the id '{}' no longer match several language "
                    + "servers which '{}' is one of: it isn't chosen", project.getName(), storedId, server.getId());
            expireAmbiguous(storedId);
            if (resolution != null && resolution.isAmbiguous()) {
                notifyAmbiguous(storedId, settings, resolution.candidates());
            }
            return;
        }
        ServerReferenceChoices.getInstance(project).choose(Kind.LANGUAGE_SERVER, storedId, server.getId());
        fireConfigurationChanged(server.getId());
    }

    private void fireConfigurationChanged(@NotNull String languageServerId) {
        handleChanged(createConfigurationChangedEvent(languageServerId));
    }

    /**
     * Tells the clients of the given language server that its configuration changed, as after Apply, and no other
     * listener: the stored settings are the same, and the detail of the LSP console would lose its edits.
     */
    void tellLanguageClients(@NotNull String languageServerId) {
        handleChanged(createConfigurationChangedEvent(languageServerId), SettingsLanguageListener.class::isInstance);
    }

    private @NotNull LanguageServerSettingsListener.LanguageServerSettingsChangedEvent createConfigurationChangedEvent(
            @NotNull String languageServerId) {
        var settings = getLanguageServerSettings(languageServerId);
        return new LanguageServerSettingsListener.LanguageServerSettingsChangedEvent(languageServerId,
                settings != null ? settings : new LanguageServerDefinitionSettings(),
                true, false, false, false, false, false, false, false, false, false);
    }

    /**
     * Returns true if the given settings, which may be missing, store the same template and the same name, which
     * decide the language server of this IDE that they apply to when they are stored with another id.
     */
    private static boolean isSameServer(@Nullable LanguageServerDefinitionSettings before,
                                        @Nullable LanguageServerDefinitionSettings after) {
        return isEquals(before != null ? before.getServerTemplateId() : null,
                after != null ? after.getServerTemplateId() : null)
                && isEquals(before != null ? before.getServerName() : null, after != null ? after.getServerName() : null);
    }

    private static @NotNull Map<String, String> getConfigurationContents(@Nullable MyState state) {
        Map<String, String> contents = new HashMap<>();
        if (state != null) {
            state.myState.forEach((id, settings) -> contents.put(id, settings.getConfigurationContent()));
        }
        return contents;
    }

    /**
     * Writes back the paths which the storage of the project expands its macros into: the directory of the project
     * as {@code $PROJECT_DIR$}, and the user's home as {@code $USER_HOME$}, as the storage writes them, and only as
     * whole names, so that {@code /x/app2} isn't taken for {@code /x/app}, nor {@code /x/app copy/lib} (#2776). On
     * Windows, a path which the user typed with escaped backslashes, as {@code C:\\Users\\me}, is written back
     * too. The directories above the project and the user's own path variables stay as they are: another member of
     * the team may have other ones.
     */
    @NotNull String collapsePathMacros(@NotNull String content) {
        var macros = PathMacroManager.getInstance(project);
        String collapsed = content;
        // The longest path first, as the project in the user's home
        var paths = Stream.of(PROJECT_DIR_MACRO, USER_HOME_MACRO)
                .map(macro -> Map.entry(macro, macros.expandPath(macro)))
                // An unknown macro stays as it is, and a root, which every path starts with, isn't written back
                .filter(path -> !path.getValue().equals(path.getKey()) && !path.getValue().isEmpty()
                        && !path.getValue().endsWith("/"))
                .sorted(Comparator.comparingInt((Map.Entry<String, String> path) -> path.getValue().length()).reversed())
                .toList();
        for (var path : paths) {
            collapsed = collapsePath(collapsed, path.getValue(), path.getKey());
            if (WINDOWS_DRIVE.matcher(path.getValue()).lookingAt()) {
                // As the user may type it in JSON, with escaped backslashes, which the storage doesn't expand to: the
                // macro, which expands to C:/Users/me, followed by \\tools, is the same path (#2776)
                collapsed = collapsePath(collapsed, path.getValue().replace("/", "\\\\"), path.getKey());
            }
        }
        return collapsed;
    }

    /**
     * Returns the given JSON with the given path, wherever it is a whole path, as the given macro.
     */
    private static @NotNull String collapsePath(@NotNull String content, @NotNull String path, @NotNull String macro) {
        var collapsed = new StringBuilder(content.length());
        int written = 0;
        int start = content.indexOf(path);
        while (start >= 0) {
            int end = start + path.length();
            if (startsAPath(content, start) && endsAPath(content, end)) {
                collapsed.append(content, written, start).append(macro);
                written = end;
                start = content.indexOf(path, end);
            } else {
                start = content.indexOf(path, start + 1);
            }
        }
        return collapsed.append(content, written, content.length()).toString();
    }

    /**
     * Returns true if a path of the given JSON which ends at the given index ends there: at the end of the text, or
     * before a separator, as the directory which contains what follows; or before a space, a quote or punctuation
     * which ends it, as in a list of paths or a command. Not if what follows up to the next separator, in the same
     * JSON string, continues the name of a directory, as in {@code /x/app copy/lib}, {@code /x/app (1)/lib} or
     * {@code /Users/me's/cache} (#2776): the separator then follows a character of a name, rather than a space or
     * punctuation which a path of its own starts after, as in {@code --root=/x/app --lib /x/app/lib}.
     * {@code /x/app copy}, which no separator follows, reads as the path followed by an argument.
     */
    private static boolean endsAPath(@NotNull String content, int end) {
        if (end == content.length()) {
            return true;
        }
        if (isNameCharacter(JsonCharacter.at(content, end).value())) {
            // Also as an escape gives it, as a letter of the name of /x/appA, typed with a unicode escape (#2776)
            return false;
        }
        char last = ' ';
        int i = end;
        while (i < content.length()) {
            if (content.charAt(i) == '"') {
                // The end of the JSON string
                return true;
            }
            // A JSON escape is read as the character which it stands for: an escaped backslash or slash is a separator,
            // an escaped quote is a quote of the name, and an escaped line break, tab or space, as a unicode escape
            // gives it, is whitespace (#2776)
            var character = JsonCharacter.at(content, i);
            if (character.value() == '/' || character.value() == '\\') {
                // Right after the path, the directory which contains what follows
                return i == end || Character.isWhitespace(last) || BEFORE_A_PATH.indexOf(last) >= 0;
            }
            last = Character.isWhitespace(character.value()) || Character.isISOControl(character.value())
                    ? ' '
                    : character.value();
            i += character.length();
        }
        return true;
    }

    /**
     * A character of JSON text, as an escape stands for it, and the length of its text.
     *
     * @param value  the character.
     * @param length the length of its text: 1, or that of its escape.
     */
    private record JsonCharacter(char value, int length) {

        /**
         * Returns the character of the given JSON text at the given index, as a unicode escape or another escape
         * stands for it when it starts there.
         */
        /**
         * Returns the character of the given JSON text which ends right before the given index, which is not 0, as a
         * unicode escape or another escape stands for it when it ends there.
         */
        static @NotNull JsonCharacter before(@NotNull String content, int end) {
            if (end >= 6 && content.charAt(end - 5) == 'u' && isEscape(content, end - 6)) {
                var character = at(content, end - 6);
                if (character.length() == 6) {
                    return character;
                }
            }
            if (end >= 2 && isEscape(content, end - 2)) {
                return at(content, end - 2);
            }
            return new JsonCharacter(content.charAt(end - 1), 1);
        }

        static @NotNull JsonCharacter at(@NotNull String content, int i) {
            char c = content.charAt(i);
            if (c != '\\' || i + 1 >= content.length()) {
                return new JsonCharacter(c, 1);
            }
            char escaped = content.charAt(i + 1);
            if (escaped == 'u' && i + 6 <= content.length()
                    && content.substring(i + 2, i + 6).chars().allMatch(digit -> Character.digit(digit, 16) >= 0)) {
                return new JsonCharacter((char) Integer.parseInt(content.substring(i + 2, i + 6), 16), 6);
            }
            return new JsonCharacter(switch (escaped) {
                case 'n' -> '\n';
                case 'r' -> '\r';
                case 't' -> '\t';
                case 'b' -> '\b';
                case 'f' -> '\f';
                default -> escaped;
            }, 2);
        }
    }

    // A character which can continue the name of a file or a directory: not a separator, whitespace, a quote, or the
    // punctuation which separates paths in a list, a command or JSON
    /**
     * Returns true if a path of the given JSON which starts at the given index starts there: at the start of the text,
     * or after a space, a quote or punctuation, also as a JSON escape stands for it, as a space typed as a unicode
     * escape after {@code --root}. Not after a character of a name, as the {@code A} of {@code A/x/app}, typed as a
     * letter or as an escape, nor inside an escape, as the escaped slash of {@code \/x/app}, where the macro would
     * follow a lone backslash (#2776).
     */
    private static boolean startsAPath(@NotNull String content, int start) {
        if (start == 0) {
            return true;
        }
        if (isEscape(content, start - 1)) {
            return false;
        }
        return !isNameCharacter(JsonCharacter.before(content, start).value());
    }

    // Whether the backslash of the given JSON text at the given index starts an escape, rather than ends the escape of
    // a backslash: when an even number of backslashes comes before it
    private static boolean isEscape(@NotNull String content, int i) {
        if (content.charAt(i) != '\\') {
            return false;
        }
        int backslashes = 0;
        while (i - backslashes > 0 && content.charAt(i - backslashes - 1) == '\\') {
            backslashes++;
        }
        return backslashes % 2 == 0;
    }

    private static boolean isNameCharacter(char c) {
        return c != '/' && c != '\\' && !Character.isWhitespace(c) && !Character.isISOControl(c)
                && NOT_NAME_CHARACTERS.indexOf(c) < 0;
    }

    /**
     * Returns the configuration of the given language server for this project, which is merged over its configuration
     * for all projects. A configuration without a JSON value, as one with comments only, is none. One which isn't
     * valid JSON, or whose value isn't a JSON object, as a hand edit of the shared file can leave it, is left out:
     * it is logged, and told once in a notification.
     *
     * @param languageServerId    the language server id.
     * @param project             the project whose macros are resolved, or null for the default project.
     * @param expandConfiguration true to expand the dotted keys into nested objects, as the Expand check box of the
     *                            configuration of all projects says.
     * @return the configuration of this project, a new JSON object which the caller owns, or null if it has none, or
     * if it is left out.
     */
    @Override
    public @Nullable JsonElement getLanguageServerConfiguration(@NotNull String languageServerId,
                                                                @Nullable Project project,
                                                                boolean expandConfiguration) {
        JsonElement configuration = super.getLanguageServerConfiguration(languageServerId, project, expandConfiguration);
        if (configuration instanceof JsonObject) {
            notifiedLeftOut.remove(languageServerId);
            return configuration;
        }
        var settings = getLanguageServerSettings(languageServerId);
        String content = settings != null ? settings.getConfigurationContent() : null;
        if (configuration != null && isNotAJsonObject(content)) {
            configurationLeftOut(languageServerId, Objects.requireNonNull(content), "it is not a JSON object", null);
        } else if (configuration != null || StringUtils.isBlank(content)) {
            // None, as an empty configuration or one with comments only, which reads as a JSON null
            notifiedLeftOut.remove(languageServerId);
        }
        return null;
    }

    @Override
    protected void configurationLeftOut(@NotNull String languageServerId,
                                        @NotNull String content,
                                        @NotNull String reason,
                                        @Nullable Throwable cause) {
        super.configurationLeftOut(languageServerId, content, reason, cause);
        if (project.isDisposed() || project.isDefault() || !notifiedLeftOut.add(languageServerId)) {
            return;
        }
        var definition = LanguageServersRegistry.getInstance().getServerDefinition(project, languageServerId);
        String name = definition != null ? definition.getDisplayName() : languageServerId;
        String message = cause != null
                ? LanguageServerBundle.message("language.server.project.configuration.invalid.notification", name, reason)
                : LanguageServerBundle.message("language.server.project.configuration.not.object.notification", name);
        var notification = new Notification(ServerMessageHandler.LSP_WINDOW_SHOW_MESSAGE_GROUP_ID, name, message,
                NotificationType.WARNING);
        notification.addAction(NotificationAction.createSimpleExpiring(
                LanguageServerBundle.message("language.server.project.configuration.notification.open"),
                () -> ShowSettingsUtil.getInstance().showSettingsDialog(project, LanguageServerListConfigurable.class,
                        configurable -> configurable.setDisplayNodeName(name))));
        Notifications.Bus.notify(notification, project);
    }

    @Override
    protected @NotNull String getScope() {
        return "the project '" + project.getName() + "'";
    }

    /**
     * Returns true if the given configuration of a project has a JSON value: content which is empty, or which has
     * comments only, has none, and is no configuration.
     *
     * @param content the configuration of a project, or null if it has none.
     * @return true if the configuration has a JSON value, or doesn't start as JSON, and false if it has no value.
     */
    @ApiStatus.Internal
    public static boolean hasJsonValue(@Nullable String content) {
        return firstToken(content) != JsonToken.END_DOCUMENT;
    }

    /**
     * Returns true if the given configuration of a project has a JSON value which isn't an object, as {@code null},
     * an array, a number, or a bare word, which lenient JSON takes as a string: it can't be merged key by key over the
     * configuration of all projects.
     *
     * @param content the configuration of a project, or null if it has none.
     * @return true if the value of the configuration isn't a JSON object, and false if it is one, if the
     * configuration has no value, or if it doesn't start as JSON.
     */
    @ApiStatus.Internal
    public static boolean isNotAJsonObject(@Nullable String content) {
        JsonToken token = firstToken(content);
        return token != null && token != JsonToken.END_DOCUMENT && token != JsonToken.BEGIN_OBJECT;
    }

    /**
     * Returns the first token of the given content, read as LSP4IJ reads a configuration, leniently, with its comments.
     *
     * @return the first token, {@link JsonToken#END_DOCUMENT} if the content has no JSON value, or null if it doesn't
     * start as JSON.
     */
    private static @Nullable JsonToken firstToken(@Nullable String content) {
        if (content == null || content.isBlank()) {
            return JsonToken.END_DOCUMENT;
        }
        try (var reader = new JsonReader(new StringReader(content))) {
            reader.setStrictness(Strictness.LENIENT);
            return reader.peek();
        } catch (EOFException e) {
            // No value, as with comments only, which the lenient parser reads as a JSON null
            return JsonToken.END_DOCUMENT;
        } catch (IOException e) {
            return null;
        }
    }
}
