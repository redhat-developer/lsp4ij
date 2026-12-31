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
package com.redhat.devtools.lsp4ij.settings.jsonSchema;

import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.intellij.json.JsonLanguage;
import com.intellij.json.psi.JsonArray;
import com.intellij.json.psi.JsonBooleanLiteral;
import com.intellij.json.psi.JsonFile;
import com.intellij.json.psi.JsonNullLiteral;
import com.intellij.json.psi.JsonNumberLiteral;
import com.intellij.json.psi.JsonObject;
import com.intellij.json.psi.JsonStringLiteral;
import com.intellij.json.psi.JsonValue;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiComment;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiErrorElement;
import com.intellij.psi.PsiFileFactory;
import com.intellij.psi.PsiWhiteSpace;
import com.intellij.psi.util.PsiTreeUtil;
import com.redhat.devtools.lsp4ij.settings.VSCodeSettingsRecovery;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Reads the settings from the tree which the JSON parser of the IDE makes of a file with errors (#2920).
 */
@ApiStatus.Internal
public final class VSCodeSettingsPsiRecovery implements VSCodeSettingsRecovery {

    private static final Logger LOGGER = LoggerFactory.getLogger(VSCodeSettingsPsiRecovery.class);

    @Override
    public @Nullable com.google.gson.JsonObject recover(@NotNull Project project, @NotNull String content) {
        var file = PsiFileFactory.getInstance(project)
                .createFileFromText("settings.json", JsonLanguage.INSTANCE, content);
        if (file instanceof JsonFile json && json.getTopLevelValue() instanceof JsonObject object) {
            var settings = readSettings(object);
            return settings.isEmpty() ? null : settings;
        }
        return null;
    }

    private static @NotNull com.google.gson.JsonObject readSettings(@NotNull JsonObject object) {
        var result = new com.google.gson.JsonObject();
        for (var property : object.getPropertyList()) {
            var name = property.getNameElement() instanceof JsonStringLiteral literal ? read(literal) : null;
            // Without a value yet, a setting has the name of the next one as its value
            var value = isName(property.getValue()) ? null : toGson(property.getValue());
            if (name != null && name.isString() && value != null) {
                result.add(name.getAsString(), value);
            }
        }
        return result;
    }

    /**
     * Returns the given value, or null if it can't be read. An object is read without what can't be read in it, and an
     * array only as a whole, as the place of an item can matter, as in the arguments of a command. One which isn't
     * closed has the settings after it in it, and isn't read.
     */
    private static @Nullable com.google.gson.JsonElement toGson(@Nullable JsonValue value) {
        if (value instanceof JsonObject object) {
            return isClosed(object, "}") ? readSettings(object) : null;
        }
        if (value instanceof JsonArray array) {
            if (!isClosed(array, "]") || PsiTreeUtil.getChildOfType(array, PsiErrorElement.class) != null) {
                return null;
            }
            var result = new com.google.gson.JsonArray();
            for (var element : array.getValueList()) {
                var item = isName(element) ? null : toGson(element);
                if (item == null) {
                    return null;
                }
                result.add(item);
            }
            return result;
        }
        if (value instanceof JsonNullLiteral) {
            return com.google.gson.JsonNull.INSTANCE;
        }
        var primitive = value != null ? read(value) : null;
        boolean readable = primitive != null && (value instanceof JsonStringLiteral && primitive.isString()
                || value instanceof JsonNumberLiteral && !primitive.isString()
                || value instanceof JsonBooleanLiteral && primitive.isBoolean());
        return readable ? primitive : null;
    }

    private static boolean isClosed(@NotNull JsonValue value, @NotNull String bracket) {
        return value.getLastChild() != null && value.getLastChild().getText().equals(bracket);
    }

    /**
     * Returns true if a colon follows the given value, which is the name of a setting then.
     */
    private static boolean isName(@Nullable JsonValue value) {
        if (!(value instanceof JsonStringLiteral)) {
            return false;
        }
        var next = PsiTreeUtil.nextLeaf(value);
        while (next != null && (next instanceof PsiWhiteSpace || next instanceof PsiComment
                || next.getTextLength() == 0)) {
            next = PsiTreeUtil.nextLeaf(next);
        }
        return next != null && next.getText().startsWith(":");
    }

    /**
     * Returns the value of the given literal, or null if it isn't complete, as a string without its last quote.
     */
    private static @Nullable JsonPrimitive read(@NotNull PsiElement literal) {
        String text = literal.getText();
        if (literal instanceof JsonStringLiteral && !text.startsWith("\"")) {
            // A string in single quotes, which Gson would read
            return null;
        }
        try {
            return JsonParser.parseString(text) instanceof JsonPrimitive primitive ? primitive : null;
        } catch (JsonParseException e) {
            LOGGER.debug("Cannot read {}", text, e);
            return null;
        }
    }
}
