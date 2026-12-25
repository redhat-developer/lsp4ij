/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.internal.adapters;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.TypeAdapter;
import com.google.gson.TypeAdapterFactory;
import com.google.gson.reflect.TypeToken;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonWriter;
import org.eclipse.lsp4j.SignatureHelp;
import org.eclipse.lsp4j.SignatureInformation;

import java.io.IOException;
import java.util.function.Function;

/**
 * Reads an {@code activeParameter} which is {@code null} in a signature help, or in one of its signatures, as no
 * active parameter: {@link #NO_ACTIVE_PARAMETER}. LSP 3.18 gives {@code null} that meaning for a client which
 * announces {@code signatureInformation.noActiveParameterSupport}, as when the argument at the cursor matches no
 * parameter, while an absent one means the first parameter. LSP4J reads both as {@code null}, and has no field for the
 * capability before eclipse-lsp4j/lsp4j#977. {@link #NO_ACTIVE_PARAMETER} is written back as {@code null}, as in the
 * {@code activeSignatureHelp} of a retrigger request, which LSP4J's Gson, which leaves out nulls, would leave out.
 */
public class NoActiveParameterTypeAdapterFactory implements TypeAdapterFactory {

    /**
     * The {@code activeParameter} of a signature help, or of a signature, which the language server gave as
     * {@code null}: no parameter is active. As VS Code's language client, which reads it as -1.
     */
    public static final int NO_ACTIVE_PARAMETER = -1;

    private static final String ACTIVE_PARAMETER = "activeParameter";

    @SuppressWarnings("unchecked")
    @Override
    public <T> TypeAdapter<T> create(Gson gson, TypeToken<T> type) {
        if (type.getRawType() == SignatureHelp.class) {
            return (TypeAdapter<T>) adapter(gson, gson.getDelegateAdapter(this, (TypeToken<SignatureHelp>) type),
                    SignatureHelp::getActiveParameter, SignatureHelp::setActiveParameter);
        }
        if (type.getRawType() == SignatureInformation.class) {
            return (TypeAdapter<T>) adapter(gson, gson.getDelegateAdapter(this, (TypeToken<SignatureInformation>) type),
                    SignatureInformation::getActiveParameter, SignatureInformation::setActiveParameter);
        }
        return null;
    }

    private static <T> TypeAdapter<T> adapter(Gson gson,
                                              TypeAdapter<T> delegate,
                                              Function<T, Integer> getter,
                                              ActiveParameterSetter<T> setter) {
        TypeAdapter<JsonElement> elements = gson.getAdapter(JsonElement.class);
        return new TypeAdapter<>() {
            @Override
            public void write(JsonWriter output, T value) throws IOException {
                // The tree has every null member, as a JSON null
                JsonElement tree = delegate.toJsonTree(value);
                if (value == null || !(tree instanceof JsonObject object)) {
                    elements.write(output, tree);
                    return;
                }
                // A null member of a signature help, or of a signature, means the same as an absent one, but for the
                // active parameter: those are left out, and the null of no active parameter is written, even by a
                // writer which leaves out nulls
                removeNulls(object, true);
                if (Integer.valueOf(NO_ACTIVE_PARAMETER).equals(getter.apply(value))) {
                    object.add(ACTIVE_PARAMETER, JsonNull.INSTANCE);
                }
                boolean serializeNulls = output.getSerializeNulls();
                output.setSerializeNulls(true);
                try {
                    elements.write(output, object);
                } finally {
                    output.setSerializeNulls(serializeNulls);
                }
            }

            @Override
            public T read(JsonReader input) throws IOException {
                JsonElement tree = elements.read(input);
                T value = delegate.fromJsonTree(tree);
                if (value != null && tree instanceof JsonObject object && object.has(ACTIVE_PARAMETER)) {
                    if (object.get(ACTIVE_PARAMETER).isJsonNull()) {
                        setter.set(value, NO_ACTIVE_PARAMETER);
                    } else if (Integer.valueOf(NO_ACTIVE_PARAMETER).equals(getter.apply(value))) {
                        // -1 as a number, which isn't a uinteger, is out of range: the first parameter, as before
                        // noActiveParameterSupport, rather than none
                        setter.set(value, 0);
                    }
                }
                return value;
            }
        };
    }

    /**
     * Removes the null members of the given element and of the objects in it, but for the active parameter of a
     * signature in a signature help: the adapter of the signature left it only as no active parameter.
     */
    private static void removeNulls(JsonElement element, boolean top) {
        if (element instanceof JsonObject object) {
            object.entrySet().removeIf(member -> member.getValue().isJsonNull()
                    && (top || !ACTIVE_PARAMETER.equals(member.getKey())));
            object.entrySet().forEach(member -> removeNulls(member.getValue(), false));
        } else if (element instanceof JsonArray array) {
            array.forEach(item -> removeNulls(item, false));
        }
    }

    @FunctionalInterface
    private interface ActiveParameterSetter<T> {
        void set(T value, Integer activeParameter);
    }
}
