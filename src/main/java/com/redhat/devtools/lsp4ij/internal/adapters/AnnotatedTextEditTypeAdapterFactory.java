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
import com.google.gson.JsonElement;
import com.google.gson.TypeAdapter;
import com.google.gson.TypeAdapterFactory;
import com.google.gson.reflect.TypeToken;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonWriter;
import org.eclipse.lsp4j.AnnotatedTextEdit;
import org.eclipse.lsp4j.TextEdit;

import java.io.IOException;

/**
 * Reads a text edit with an {@code annotationId} as an {@link AnnotatedTextEdit} (LSP 3.16). LSP4J reads the edits of
 * a {@code TextDocumentEdit} as {@link TextEdit}s, which have no annotation ID, so the change annotation of an edit,
 * which can ask the user to confirm it, would be lost. An edit without one stays a {@link TextEdit}.
 */
public class AnnotatedTextEditTypeAdapterFactory implements TypeAdapterFactory {

    private static final String ANNOTATION_ID = "annotationId";

    @SuppressWarnings("unchecked")
    @Override
    public <T> TypeAdapter<T> create(Gson gson, TypeToken<T> type) {
        if (type.getRawType() != TextEdit.class) {
            return null;
        }
        var textEditAdapter = gson.getDelegateAdapter(this, TypeToken.get(TextEdit.class));
        var annotatedTextEditAdapter = gson.getAdapter(AnnotatedTextEdit.class);
        var jsonElementAdapter = gson.getAdapter(JsonElement.class);
        return (TypeAdapter<T>) new TypeAdapter<TextEdit>() {
            @Override
            public void write(JsonWriter output, TextEdit value) throws IOException {
                if (value instanceof AnnotatedTextEdit annotated) {
                    annotatedTextEditAdapter.write(output, annotated);
                } else {
                    textEditAdapter.write(output, value);
                }
            }

            @Override
            public TextEdit read(JsonReader input) throws IOException {
                JsonElement json = jsonElementAdapter.read(input);
                if (json != null && json.isJsonObject() && json.getAsJsonObject().has(ANNOTATION_ID)) {
                    return annotatedTextEditAdapter.fromJsonTree(json);
                }
                return textEditAdapter.fromJsonTree(json);
            }
        };
    }
}
