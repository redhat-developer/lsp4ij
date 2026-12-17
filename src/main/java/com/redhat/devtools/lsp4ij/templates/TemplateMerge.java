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
package com.redhat.devtools.lsp4ij.templates;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.intellij.openapi.util.text.StringUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * The three-way merge of a value of a user-defined server with the value of its template (#2589): the server's value,
 * the value of its base, which the template had when the server took it, and the value of the template now.
 * <ul>
 *     <li>A value which the template didn't change keeps the server's.</li>
 *     <li>A value which the server didn't change takes the template's.</li>
 *     <li>A value which both changed, each in its own way, is a conflict, which the user resolves.</li>
 * </ul>
 * A JSON value is merged so key by key, recursively: a key which the template added is added, a key of the base which
 * the user deleted stays deleted, and a key which the template deleted, and the user didn't change, is deleted. A
 * value which isn't JSON, or isn't valid JSON, and an array are merged whole.
 * <p>
 * A value is a text, the empty text for a value which a side doesn't have. Line separators don't count, nor, for a
 * JSON value, how its JSON is formatted: a result which one side has keeps its text, and another one is written as
 * the templates are, with two spaces. A JSON value which is an empty object is the same as an empty value.
 */
@ApiStatus.Internal
public final class TemplateMerge {

    // A key whose value is null is kept, as the server or the template has it
    private static final Gson GSON = new GsonBuilder()
            .setPrettyPrinting()
            .disableHtmlEscaping()
            .serializeNulls()
            .create();

    /**
     * The result of the merge of a value.
     *
     * @param value    the merged value, or null for a conflict.
     * @param conflict true if the server and the template both changed the value, each in its own way.
     */
    public record Result(@Nullable String value, boolean conflict) {

        private static @NotNull Result merged(@NotNull String value) {
            return new Result(value, false);
        }

        private static final Result CONFLICT = new Result(null, true);
    }

    private TemplateMerge() {
    }

    /**
     * Merges the given value of a server with the value of its template.
     *
     * @param server   the value of the server, empty if it has none.
     * @param base     the value of its base, which the template had when the server took it, empty if it had none.
     * @param template the value of the template now, empty if it has none.
     * @param json     true for a JSON value, which is merged key by key.
     * @return the merged value, or a conflict.
     */
    public static @NotNull Result merge(@NotNull String server,
                                        @NotNull String base,
                                        @NotNull String template,
                                        boolean json) {
        if (json) {
            var l = parse(server);
            var b = parse(base);
            var r = parse(template);
            // A side which isn't valid JSON is merged as a text
            if (l.isPresent() && b.isPresent() && r.isPresent()) {
                var state = new MergeState();
                JsonElement merged = merge(l.get().value(), b.get().value(), r.get().value(), state);
                if (state.conflict) {
                    return Result.CONFLICT;
                }
                return Result.merged(toText(merged, server, template));
            }
        }
        String l = normalize(server);
        String b = normalize(base);
        String r = normalize(template);
        if (l.equals(r) || b.equals(r)) {
            return Result.merged(l);
        }
        if (b.equals(l)) {
            return Result.merged(r);
        }
        return Result.CONFLICT;
    }

    /**
     * Returns the given value of a server with the keys which the given value of its template has and it lacks, at
     * every level of its JSON: what an update can suggest to a server without a base, which can't tell what the
     * template changed since the server took it (#2589). The values which the server has are kept, whatever the
     * template has.
     *
     * @param server   the JSON value of the server, empty if it has none.
     * @param template the JSON value of the template now, empty if it has none.
     * @return the value of the server with the keys of the template which it lacks, the template's value for a server
     * without one, or the server's value if neither is a JSON object, or valid JSON.
     */
    public static @NotNull String withMissingKeys(@NotNull String server, @NotNull String template) {
        var l = parse(server);
        var r = parse(template);
        if (l.isEmpty() || r.isEmpty() || r.get().value() == null) {
            return normalize(server);
        }
        JsonElement serverValue = l.get().value();
        if (serverValue == null) {
            return normalize(template);
        }
        if (!serverValue.isJsonObject() || !r.get().value().isJsonObject()) {
            return normalize(server);
        }
        JsonObject merged = serverValue.getAsJsonObject().deepCopy();
        addMissingKeys(merged, r.get().value().getAsJsonObject());
        return toText(merged, server, template);
    }

    /**
     * Returns true if the given values are the same, the line separators aside, and for JSON values, how their JSON
     * is formatted: an empty object is the same as an empty value.
     *
     * @param value a value.
     * @param other another value.
     * @param json  true for JSON values.
     * @return true if the values are the same.
     */
    public static boolean isSame(@NotNull String value, @NotNull String other, boolean json) {
        if (json) {
            var l = parse(value);
            var r = parse(other);
            if (l.isPresent() && r.isPresent()) {
                return Objects.equals(l.get().value(), r.get().value());
            }
        }
        return normalize(value).equals(normalize(other));
    }

    /**
     * Returns true if the given JSON value can be saved: valid JSON, as leniently as the merge reads it, or an empty
     * value, which deletes the value.
     *
     * @param value a JSON value.
     * @return true if the value is valid JSON, or empty.
     */
    public static boolean isValidJson(@NotNull String value) {
        return parse(value).isPresent();
    }

    /**
     * Returns the given text with {@code \n} as its line separators, as a document of the IDE has it.
     *
     * @param text a text.
     * @return the text with {@code \n} as its line separators.
     */
    public static @NotNull String normalize(@NotNull String text) {
        return StringUtil.convertLineSeparators(text);
    }

    /**
     * Whether the merge of a JSON value found a conflict at one of its keys.
     */
    private static final class MergeState {
        private boolean conflict;
    }

    /**
     * Merges JSON values, null for a value which a side doesn't have.
     */
    private static @Nullable JsonElement merge(@Nullable JsonElement l,
                                               @Nullable JsonElement b,
                                               @Nullable JsonElement r,
                                               @NotNull MergeState state) {
        if (Objects.equals(l, r) || Objects.equals(b, r)) {
            return l;
        }
        if (Objects.equals(b, l)) {
            return r;
        }
        if (l != null && l.isJsonObject() && r != null && r.isJsonObject() && (b == null || b.isJsonObject())) {
            JsonObject server = l.getAsJsonObject();
            JsonObject base = b != null ? b.getAsJsonObject() : new JsonObject();
            JsonObject template = r.getAsJsonObject();
            // The keys of the server in their order, then those which the template added
            Set<String> keys = new LinkedHashSet<>(server.keySet());
            keys.addAll(template.keySet());
            JsonObject merged = new JsonObject();
            for (String key : keys) {
                JsonElement value = merge(server.get(key), base.get(key), template.get(key), state);
                if (value != null) {
                    merged.add(key, value);
                }
            }
            return merged;
        }
        state.conflict = true;
        return l;
    }

    private static void addMissingKeys(@NotNull JsonObject server, @NotNull JsonObject template) {
        for (var entry : template.entrySet()) {
            JsonElement value = server.get(entry.getKey());
            if (value == null) {
                server.add(entry.getKey(), entry.getValue().deepCopy());
            } else if (value.isJsonObject() && entry.getValue().isJsonObject()) {
                addMissingKeys(value.getAsJsonObject(), entry.getValue().getAsJsonObject());
            }
        }
    }

    /**
     * Returns the text of the given merged JSON: the text of the server or of the template if it has the same JSON, so
     * that its formatting stays, or the JSON written as the templates are otherwise.
     */
    private static @NotNull String toText(@Nullable JsonElement merged, @NotNull String server, @NotNull String template) {
        if (parse(server).map(l -> Objects.equals(merged, l.value())).orElse(false)) {
            return normalize(server);
        }
        if (parse(template).map(r -> Objects.equals(merged, r.value())).orElse(false)) {
            return normalize(template);
        }
        return merged != null ? GSON.toJson(merged) : "";
    }

    /**
     * The JSON of a value, null for an empty value.
     */
    private record Json(@Nullable JsonElement value) {
    }

    /**
     * Returns the JSON of the given text, with a null value for an empty text, or for an empty object, which a server
     * has as well as an empty value, as the configuration {@code {}} of a template without one, or nothing if it isn't
     * valid JSON.
     */
    private static @NotNull Optional<Json> parse(@NotNull String text) {
        if (text.isBlank()) {
            return Optional.of(new Json(null));
        }
        try {
            JsonElement value = JsonParser.parseString(text);
            boolean empty = value.isJsonNull() || (value.isJsonObject() && value.getAsJsonObject().isEmpty());
            return Optional.of(new Json(empty ? null : value));
        } catch (RuntimeException e) {
            // Merged as a text
            return Optional.empty();
        }
    }
}
