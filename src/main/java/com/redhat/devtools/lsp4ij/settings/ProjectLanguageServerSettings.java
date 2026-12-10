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
import com.intellij.notification.Notification;
import com.intellij.notification.NotificationAction;
import com.intellij.notification.NotificationType;
import com.intellij.notification.Notifications;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.PathMacroManager;
import com.intellij.openapi.components.State;
import com.intellij.openapi.components.Storage;
import com.intellij.openapi.options.ShowSettingsUtil;
import com.intellij.openapi.project.Project;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.ServerMessageHandler;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.EOFException;
import java.io.IOException;
import java.io.StringReader;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static com.redhat.devtools.lsp4ij.settings.LanguageServerView.isEquals;

/**
 * Language server settings for a given Language server definition stored in Project scope, in
 * {@code .idea/LanguageServersSettings.xml}, which a team that commits {@code .idea} shares.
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
public class ProjectLanguageServerSettings extends LanguageServerSettings {

    // A character which can continue the name of a file or a directory: not a separator, a space, a quote, or the
    // punctuation which separates paths in a list, a command or JSON
    private static final String NAME_CHARACTER = "[^/\\\\\\s\"':;,=()\\[\\]{}<>|]";
    private static final String PROJECT_DIR_MACRO = "$PROJECT_DIR$";
    private static final String USER_HOME_MACRO = "$USER_HOME$";

    private final @NotNull Project project;
    // Set once IntelliJ has loaded the settings when the project opens: a later load comes from a change of the file
    private volatile boolean initialized;
    // The language servers whose configuration was told to be left out, until it is read again
    private final Set<String> notifiedLeftOut = ConcurrentHashMap.newKeySet();

    /**
     * Creates the settings of the given project, as IntelliJ does for its service.
     *
     * @param project the project whose path macros, such as {@code $PROJECT_DIR$}, the configuration keeps.
     */
    public ProjectLanguageServerSettings(@NotNull Project project) {
        this.project = project;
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
        if (!initialized) {
            super.loadState(state);
            return;
        }
        // Loaded again, after a change of the shared file, as a pull from version control: the language servers whose
        // configuration changed are told, as after Apply
        Map<String, String> before = getConfigurationContents(getState());
        super.loadState(state);
        Map<String, String> after = getConfigurationContents(state);
        Set<String> languageServerIds = new HashSet<>(before.keySet());
        languageServerIds.addAll(after.keySet());
        languageServerIds.removeIf(id -> isEquals(before.get(id), after.get(id)));
        if (!languageServerIds.isEmpty()) {
            // Not on the thread of the storage, as Apply tells its listeners on the event dispatch thread
            ApplicationManager.getApplication().invokeLater(() -> languageServerIds.forEach(this::fireConfigurationChanged),
                    project.getDisposed());
        }
    }

    @Override
    public void initializeComponent() {
        initialized = true;
    }

    private void fireConfigurationChanged(@NotNull String languageServerId) {
        var settings = getLanguageServerSettings(languageServerId);
        handleChanged(new LanguageServerSettingsListener.LanguageServerSettingsChangedEvent(languageServerId,
                settings != null ? settings : new LanguageServerDefinitionSettings(),
                true, false, false, false, false, false, false, false, false, false));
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
     * whole names, so that {@code /x/app2} isn't taken for {@code /x/app}. The directories above the project and the
     * user's own path variables stay as they are: another member of the team may have other ones.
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
            collapsed = Pattern.compile("(?<!" + NAME_CHARACTER + ")" + Pattern.quote(path.getValue())
                            + "(?!" + NAME_CHARACTER + ")")
                    .matcher(collapsed)
                    .replaceAll(Matcher.quoteReplacement(path.getKey()));
        }
        return collapsed;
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
        var definition = LanguageServersRegistry.getInstance().getServerDefinition(languageServerId);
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
