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
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSyntaxException;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.redhat.devtools.lsp4ij.client.SettingsHelper;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Reads the JSON of a {@code .vscode/settings.json}, finds the settings in it which are for one language server, and
 * merges them between the configurations of that language server (#2920).
 */
@ApiStatus.Internal
public final class VSCodeSettingsJson {

    private static final Logger LOGGER = LoggerFactory.getLogger(VSCodeSettingsJson.class);

    private static final String WORKSPACE_FOLDER = "${workspaceFolder}";
    private static final Pattern VARIABLE = Pattern.compile("\\$\\{[^}]*}");

    /**
     * The first segments of settings of VS Code itself, which are never those of a language server, though its
     * configuration or its JSON Schema can have a key of that name: ESLint has {@code problems}, where VS Code has
     * {@code problems.autoReveal}. The others are names which a language server may well use too.
     */
    private static final Set<String> SECTIONS_OF_VS_CODE = Set.of("debug", "editor", "extensions", "files", "http",
            "output", "problems", "search", "security", "terminal", "testing", "window", "workbench");

    /**
     * The section of gopls, which reads only the last segment of a name in it: {@code ui.diagnostic.staticcheck} and
     * {@code staticcheck} are the same setting, and it refuses a configuration which has both.
     */
    private static final String GOPLS = "gopls";

    /**
     * The name of a setting, also with the names of the objects which it is in.
     */
    private static final Pattern SETTING_NAME = Pattern.compile("[\\w-]+([.][\\w-]+)*");

    private VSCodeSettingsJson() {
    }

    /**
     * Parses the given content, in which comments and trailing commas are allowed. A file without a value has no
     * settings.
     *
     * @param content the content of the file.
     * @return the settings of the file.
     * @throws JsonParseException if the content isn't valid, or is another value than an object.
     */
    public static @NotNull JsonObject parse(@NotNull String content) {
        String json = withoutCommentsAndTrailingCommas(content);
        if (json.isBlank()) {
            return new JsonObject();
        }
        // Without it, Gson reads an unfinished word as a string, as "tru"
        var reader = new JsonReader(new StringReader(json));
        reader.setStrictness(Strictness.STRICT);
        if (!(JsonParser.parseReader(reader) instanceof JsonObject settings)) {
            throw new JsonSyntaxException("The value is not a JSON object");
        }
        try {
            // Gson reads the first value only, as before a } too many
            if (reader.peek() != JsonToken.END_DOCUMENT) {
                throw new JsonSyntaxException("The JSON object is followed by something else");
            }
        } catch (IOException e) {
            throw new JsonSyntaxException(e);
        }
        return settings;
    }

    /**
     * Gson refuses a trailing comma in an object, and reads one in an array as another element, which is null.
     */
    private static @NotNull String withoutCommentsAndTrailingCommas(@NotNull String content) {
        var json = new StringBuilder(content.length());
        // The index in the result of a comma which only white space and comments follow so far, or -1
        int comma = -1;
        int length = content.length();
        for (int i = content.startsWith("\uFEFF") ? 1 : 0; i < length; i++) {
            char c = content.charAt(i);
            if (c == '"') {
                int end = endOfString(content, i);
                json.append(content, i, end);
                i = end - 1;
                comma = -1;
            } else if (content.startsWith("//", i)) {
                while (i + 1 < length && content.charAt(i + 1) != '\n' && content.charAt(i + 1) != '\r') {
                    i++;
                }
            } else if (content.startsWith("/*", i)) {
                int end = content.indexOf("*/", i + 2);
                i = end < 0 ? length : end + 1;
                json.append(' ');
            } else {
                if ((c == '}' || c == ']') && comma >= 0) {
                    json.setCharAt(comma, ' ');
                }
                if (c == ',') {
                    comma = json.length();
                } else if (!Character.isWhitespace(c)) {
                    comma = -1;
                }
                json.append(c);
            }
        }
        return json.toString();
    }

    private static int endOfString(@NotNull String content, int start) {
        for (int i = start + 1; i < content.length(); i++) {
            char c = content.charAt(i);
            if (c == '\\') {
                i++;
            } else if (c == '"') {
                return i + 1;
            }
        }
        return content.length();
    }

    /**
     * Returns the sections of the settings of a language server, as {@code gopls} or {@code rust-analyzer}: the first
     * segments of the keys which its JSON Schema and its configurations have, without those of VS Code itself.
     *
     * @param schema         the content of its JSON Schema, or null.
     * @param configurations the contents of its configurations, each of which may be null.
     * @return the sections.
     */
    static @NotNull Set<String> getSections(@Nullable String schema, @Nullable String... configurations) {
        Set<String> sections = new HashSet<>();
        if (parseLeniently(schema) instanceof JsonObject object
                && object.get("properties") instanceof JsonObject properties) {
            addSections(properties, sections);
        }
        for (String configuration : configurations) {
            if (parseLeniently(configuration) instanceof JsonObject object) {
                addSections(object, sections);
            }
        }
        return Set.copyOf(sections);
    }

    private static void addSections(@NotNull JsonObject object, @NotNull Set<String> sections) {
        object.keySet().stream()
                .filter(VSCodeSettingsJson::isOfLanguageServer)
                .map(VSCodeSettingsJson::getSection)
                .forEach(sections::add);
    }

    /**
     * Returns true if the given key of the JSON Schema or of the configuration of a language server is a setting of it
     * in the file, and not one of VS Code itself.
     */
    public static boolean isOfLanguageServer(@NotNull String key) {
        String section = getSection(key);
        // As "$schema", which is no setting
        return !key.startsWith("$") && !section.isEmpty() && !SECTIONS_OF_VS_CODE.contains(section);
    }

    private static @Nullable JsonElement parseLeniently(@Nullable String content) {
        if (content == null || content.isBlank()) {
            return null;
        }
        try {
            return JsonParser.parseString(content);
        } catch (JsonParseException e) {
            // The read of the configuration itself tells it, and the schema of the editor of the file that of a schema
            LOGGER.debug("No sections of invalid JSON", e);
            return null;
        }
    }

    private static @NotNull String getSection(@NotNull String key) {
        int dot = key.indexOf('.');
        return dot < 0 ? key : key.substring(0, dot);
    }

    /**
     * Returns the settings of the given sections, as the file writes them. The blocks of a language, as
     * {@code [typescript]}, are none. {@code ${workspaceFolder}} is replaced in the values; a setting which has another
     * variable, which only VS Code or its extensions know, is left out, so that the language server doesn't get it as
     * a path or a command.
     *
     * @param settings        the settings of the file.
     * @param sections        the sections of the language server.
     * @param workspaceFolder the folder which has {@code .vscode}.
     * @return the settings for the language server, empty if there are none.
     */
    static @NotNull JsonObject filter(@NotNull JsonObject settings,
                                      @NotNull Set<String> sections,
                                      @NotNull String workspaceFolder) {
        var filtered = new JsonObject();
        for (var entry : settings.entrySet()) {
            if (sections.contains(getSection(entry.getKey())) && !entry.getKey().startsWith("[")) {
                JsonElement value = resolve(entry.getKey(), entry.getValue(), workspaceFolder);
                if (value != null) {
                    filtered.add(entry.getKey(), value);
                }
            }
        }
        return filtered;
    }

    /**
     * Returns the settings of the file which the client configuration of a language server declares, with their names
     * in the configuration of the language server, and each in the objects which its name has:
     * {@code "eslint.format.enable"} and {@code {"eslint": {"format": {"enable": …}}}} are the same one. Variables
     * are treated as {@link #filter(JsonObject, Set, String)} does.
     *
     * @param settings        the settings of the file.
     * @param declared        the names of the settings of the language server.
     * @param workspaceFolder the folder which has {@code .vscode}.
     * @return the settings for the language server, empty if there are none.
     */
    static @NotNull JsonObject rename(@NotNull JsonObject settings,
                                      @NotNull VSCodeSettingNames declared,
                                      @NotNull String workspaceFolder) {
        var renamed = new JsonObject();
        declared.names().forEach((name, serverName) -> forEachNamed(settings, name, (rest, value) -> {
            JsonElement resolved = resolve(rest.isEmpty() ? name : name + "." + rest, value, workspaceFolder);
            if (resolved != null) {
                List<String> path = new ArrayList<>(List.of(serverName.split("[.]", -1)));
                if (serverName.equals(GOPLS) && !rest.isEmpty()) {
                    // Whose settings have dotted names
                    path.add(rest);
                } else if (!rest.isEmpty()) {
                    path.addAll(List.of(rest.split("[.]", -1)));
                }
                put(renamed, path, resolved);
            }
        }));
        return renamed;
    }

    /**
     * Calls the given consumer with each value in the given object which is the setting of the given name, or is below
     * it, with what follows the name in its key then, and an empty string otherwise.
     */
    private static void forEachNamed(@NotNull JsonObject object,
                                     @NotNull String name,
                                     @NotNull BiConsumer<String, JsonElement> consumer) {
        for (var entry : object.entrySet()) {
            String key = entry.getKey();
            if (key.equals(name)) {
                consumer.accept("", entry.getValue());
            } else if (key.startsWith(name + ".")) {
                consumer.accept(key.substring(name.length() + 1), entry.getValue());
            } else if (name.startsWith(key + ".") && entry.getValue() instanceof JsonObject child) {
                forEachNamed(child, name.substring(key.length() + 1), consumer);
            }
        }
    }

    /**
     * Returns a copy of the given value with its variables resolved, or null if nothing of it is left.
     */
    private static @Nullable JsonElement resolve(@NotNull String key,
                                                 @NotNull JsonElement value,
                                                 @NotNull String workspaceFolder) {
        if (value instanceof JsonObject object && !object.isEmpty()) {
            var resolved = new JsonObject();
            for (var entry : object.entrySet()) {
                JsonElement member = resolve(key + "." + entry.getKey(), entry.getValue(), workspaceFolder);
                if (member != null) {
                    resolved.add(entry.getKey(), member);
                }
            }
            return resolved.isEmpty() ? null : resolved;
        }
        JsonElement resolved = value.deepCopy();
        if (resolved instanceof JsonPrimitive primitive && primitive.isString()) {
            resolved = new JsonPrimitive(primitive.getAsString().replace(WORKSPACE_FOLDER, workspaceFolder));
        } else if (resolved.isJsonArray() && resolved.toString().contains(WORKSPACE_FOLDER)) {
            // In the JSON of the array, also in the objects which it has
            String escaped = new JsonPrimitive(workspaceFolder).toString();
            resolved = JsonParser.parseString(resolved.toString()
                    .replace(WORKSPACE_FOLDER, escaped.substring(1, escaped.length() - 1)));
        }
        Matcher variable = VARIABLE.matcher(resolved.toString());
        if (variable.find()) {
            LOGGER.debug("The setting '{}' of .vscode/settings.json is left out: it has the variable {}", key,
                    variable.group());
            return null;
        }
        return resolved;
    }

    /**
     * Merges the given settings of the file over the lower configuration, and the upper one over both, as
     * {@link SettingsHelper#mergeSettings(JsonElement, JsonElement)} does. A setting of the file is the same one as
     * that of a configuration which writes it in another way, as {@code "server.log.level"} and
     * {@code {"server": {"log": {"level": …}}}}: it takes the form which the configuration has, so that the language
     * server never gets a setting twice. One which no configuration has takes the form of the file, whose dotted
     * top-level keys are expanded if {@code expand} is true; the keys in an object stay as they are, as in VS Code.
     *
     * @param lower  the configuration which the settings of the file win over, or null.
     * @param file   the settings of the file.
     * @param upper  the configuration which wins over the settings of the file, or null.
     * @param expand true to expand the dotted top-level keys of the file.
     * @return a new element.
     */
    static @Nullable JsonElement merge(@Nullable JsonElement lower,
                                       @NotNull JsonObject file,
                                       @Nullable JsonElement upper,
                                       boolean expand) {
        JsonElement above = upper != null && upper.isJsonNull() ? null : upper;
        JsonObject merged = lower instanceof JsonObject object ? object.deepCopy() : new JsonObject();
        JsonObject upperObject = above instanceof JsonObject object ? object : new JsonObject();
        for (var entry : withGoplsNamesOf(file, upperObject, merged).entrySet()) {
            String key = entry.getKey();
            forEachSetting(expand ? List.of(key.split("[.]", -1)) : List.of(key), entry.getValue(), (path, value) -> {
                if (!has(upperObject, path)) {
                    putSetting(merged, align(path, upperObject), value);
                }
            });
        }
        if (above != null && !(above instanceof JsonObject)) {
            return above.deepCopy();
        }
        for (var entry : upperObject.entrySet()) {
            String key = entry.getKey();
            if (!merged.has(key) && (findKey(merged, List.of(key)) != null || hasKeyBelow(merged, key))) {
                // The lower configuration writes the section in the other form
                forEachSetting(List.of(key), entry.getValue(), (path, value) -> putSetting(merged, path, value));
            } else {
                merged.add(key, SettingsHelper.mergeSettings(merged.get(key), entry.getValue()));
            }
        }
        return merged;
    }

    /**
     * Puts the given value in the given configuration, instead of the settings below it which have a dotted top-level
     * key, as {@code server.log} for {@code server}. Only a top-level key is always the name of a setting: one in an
     * object can be a file name pattern or a URL, which another one may start with.
     */
    private static void putSetting(@NotNull JsonObject configuration,
                                   @NotNull List<String> path,
                                   @NotNull JsonElement value) {
        String prefix = String.join(".", path) + ".";
        var below = new JsonObject();
        configuration.entrySet().stream()
                .filter(entry -> entry.getKey().startsWith(prefix))
                .forEach(entry -> below.add(entry.getKey().substring(prefix.length()), entry.getValue()));
        if (!below.isEmpty()) {
            if (value instanceof JsonObject object && object.isEmpty()) {
                // An empty object merged over the settings below it changes nothing
                return;
            }
            configuration.keySet().removeIf(name -> name.startsWith(prefix));
            if (value.isJsonObject()) {
                // A map: those below it are entries of it
                put(configuration, path, below);
            }
        }
        put(configuration, path, value);
    }

    private static boolean hasKeyBelow(@NotNull JsonObject configuration, @NotNull String key) {
        return configuration.keySet().stream().anyMatch(name -> name.startsWith(key + "."));
    }

    /**
     * Returns the given settings of the file, whose settings of gopls have the names which the given configurations,
     * the first one first, write them with.
     */
    private static @NotNull JsonObject withGoplsNamesOf(@NotNull JsonObject file,
                                                        @NotNull JsonObject... configurations) {
        var gopls = new JsonObject();
        var result = new JsonObject();
        for (var entry : file.entrySet()) {
            if (entry.getKey().equals(GOPLS) && entry.getValue() instanceof JsonObject section) {
                section.entrySet().forEach(setting -> gopls.add(setting.getKey(), setting.getValue()));
            } else if (entry.getKey().startsWith(GOPLS + ".")) {
                gopls.add(entry.getKey().substring(GOPLS.length() + 1), entry.getValue());
            } else {
                result.add(entry.getKey(), entry.getValue());
            }
        }
        if (gopls.isEmpty()) {
            return file;
        }
        var renamed = new JsonObject();
        for (var entry : gopls.entrySet()) {
            String name = getLastSegment(entry.getKey());
            renamed.add(Stream.of(configurations)
                    .flatMap(VSCodeSettingsJson::getGoplsNames)
                    .filter(key -> getLastSegment(key).equals(name))
                    .findFirst()
                    .orElse(entry.getKey()), entry.getValue());
        }
        result.add(GOPLS, renamed);
        return result;
    }

    private static @NotNull Stream<String> getGoplsNames(@NotNull JsonObject configuration) {
        String prefix = GOPLS + ".";
        return Stream.concat(
                configuration.get(GOPLS) instanceof JsonObject section ? section.keySet().stream() : Stream.empty(),
                configuration.keySet().stream()
                        .filter(key -> key.startsWith(prefix))
                        .map(key -> key.substring(prefix.length())));
    }

    private static @NotNull String getLastSegment(@NotNull String key) {
        return key.substring(key.lastIndexOf('.') + 1);
    }

    /**
     * Calls the given consumer with each setting in the given value, which is a map, an empty object, or no object.
     */
    private static void forEachSetting(@NotNull List<String> path,
                                       @NotNull JsonElement value,
                                       @NotNull BiConsumer<List<String>, JsonElement> consumer) {
        if (value instanceof JsonObject object && !object.isEmpty() && !isMap(path, object)) {
            for (var entry : object.entrySet()) {
                List<String> memberPath = new ArrayList<>(path);
                memberPath.add(entry.getKey());
                forEachSetting(memberPath, entry.getValue(), consumer);
            }
        } else {
            consumer.accept(path, value);
        }
    }

    /**
     * Returns true if a key of the given object can't be the name of a setting: the object is the value of a setting
     * then, and its keys must stay as they are. So is one with a file name pattern or a URL, and one with a dotted key,
     * as {@code foo.txt}, unless it is a whole section, as {@code gopls}, whose settings can have dotted names.
     */
    private static boolean isMap(@NotNull List<String> path, @NotNull JsonObject object) {
        boolean section = path.size() == 1 && !path.get(0).contains(".");
        return object.keySet().stream()
                .anyMatch(key -> !SETTING_NAME.matcher(key).matches() || !section && key.contains("."));
    }

    private static boolean has(@NotNull JsonObject object, @NotNull List<String> path) {
        String key = findKey(object, path);
        if (key == null) {
            return false;
        }
        List<String> rest = after(key, path);
        // A value which isn't an object replaces all which is below it. An object is merged over the value of the file,
        // which may replace an object of the lower configuration
        return !(object.get(key) instanceof JsonObject child) || !rest.isEmpty() && has(child, rest);
    }

    /**
     * Returns the given path with the keys of the given object, as far as it has them: {@code server} and
     * {@code log.level} for {@code server.log.level} if the object has an object {@code server}.
     */
    private static @NotNull List<String> align(@NotNull List<String> path, @NotNull JsonObject object) {
        List<String> aligned = new ArrayList<>();
        List<String> rest = path;
        JsonObject current = object;
        String key;
        while (current != null && !rest.isEmpty() && (key = findKey(current, rest)) != null) {
            aligned.add(key);
            rest = after(key, rest);
            current = current.get(key) instanceof JsonObject child ? child : null;
        }
        aligned.addAll(current != null ? flattenAsSiblings(current, rest) : rest);
        return aligned;
    }

    /**
     * Returns the given path, of which the given object has no key, as one dotted key if the object writes the other
     * settings below its first segment so, as {@code server.mode} for {@code server} and {@code log}: with both forms,
     * a request of the section {@code server} would find the settings of one of them only.
     */
    private static @NotNull List<String> flattenAsSiblings(@NotNull JsonObject object, @NotNull List<String> path) {
        return path.size() > 1 && object.keySet().stream().anyMatch(key -> key.startsWith(path.get(0) + "."))
                ? List.of(String.join(".", path))
                : path;
    }

    private static void put(@NotNull JsonObject object, @NotNull List<String> givenPath, @NotNull JsonElement value) {
        String found = findKey(object, givenPath);
        List<String> path = found != null ? givenPath : flattenAsSiblings(object, givenPath);
        String key = found != null ? found : path.get(0);
        List<String> rest = found != null ? after(found, path) : path.subList(1, path.size());
        JsonElement existing = object.get(key);
        if (rest.isEmpty()) {
            object.add(key, SettingsHelper.mergeSettings(existing, value));
            return;
        }
        JsonObject child;
        if (existing instanceof JsonObject existingObject) {
            child = existingObject;
        } else {
            child = new JsonObject();
            object.add(key, child);
        }
        put(child, rest, value);
    }

    /**
     * Returns the longest key of the given object which the given path starts with, whose segments a dot separates in
     * the key, or null if it has none.
     */
    private static @Nullable String findKey(@NotNull JsonObject object, @NotNull List<String> path) {
        String joined = String.join(".", path);
        for (int end = joined.length(); end > 0; end = joined.lastIndexOf('.', end - 1)) {
            String key = joined.substring(0, end);
            if (object.has(key)) {
                return key;
            }
        }
        return null;
    }

    /**
     * Returns what follows the given key in the given path, which starts with it.
     */
    private static @NotNull List<String> after(@NotNull String key, @NotNull List<String> path) {
        // The key and the dot after it
        int length = key.length() + 1;
        for (int i = 0; i < path.size(); i++) {
            String name = path.get(i);
            if (length < name.length() + 1) {
                List<String> rest = new ArrayList<>(path.subList(i, path.size()));
                rest.set(0, name.substring(length));
                return rest;
            }
            length -= name.length() + 1;
        }
        return List.of();
    }
}
