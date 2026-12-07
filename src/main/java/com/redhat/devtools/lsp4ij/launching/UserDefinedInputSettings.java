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
package com.redhat.devtools.lsp4ij.launching;

import com.intellij.util.xmlb.annotations.Attribute;
import com.intellij.util.xmlb.annotations.Tag;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedInput;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;

/**
 * An input of the command of a user-defined language server, as its settings keep it: the declaration of the input,
 * without its value, which the settings keep apart (#2368).
 */
@Tag("input")
public class UserDefinedInputSettings {

    @Attribute("id")
    private String id;

    @Attribute("description")
    private String description;

    @Attribute("optional")
    private boolean optional;

    @Attribute("filledBy")
    private String filledBy;

    public UserDefinedInputSettings() {
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public boolean isOptional() {
        return optional;
    }

    public void setOptional(boolean optional) {
        this.optional = optional;
    }

    public String getFilledBy() {
        return filledBy;
    }

    public void setFilledBy(String filledBy) {
        this.filledBy = filledBy;
    }

    /**
     * Returns the inputs which the given settings keep, without those which have no id. An input without a
     * description shows its id instead.
     *
     * @param settings the settings of the inputs, or null if there are none.
     * @return the inputs.
     */
    public static @NotNull List<UserDefinedInput> toInputs(@Nullable List<UserDefinedInputSettings> settings) {
        if (settings == null) {
            return List.of();
        }
        return settings.stream()
                .filter(input -> input.id != null && !input.id.isBlank())
                .map(input -> new UserDefinedInput(input.id,
                        input.description != null && !input.description.isBlank() ? input.description : input.id,
                        input.optional,
                        UserDefinedInput.FILLED_BY_INSTALLER.equals(input.filledBy)))
                .toList();
    }

    /**
     * Returns the settings which keep the given inputs, or null for no inputs, so that the settings of a language
     * server without inputs stay as they were.
     *
     * @param inputs the inputs.
     * @return the settings of the inputs, or null if there are none.
     */
    public static @Nullable List<UserDefinedInputSettings> toInputSettings(@NotNull List<UserDefinedInput> inputs) {
        if (inputs.isEmpty()) {
            return null;
        }
        return inputs.stream()
                .map(input -> {
                    var settings = new UserDefinedInputSettings();
                    settings.setId(input.id());
                    settings.setDescription(input.description());
                    settings.setOptional(input.optional());
                    settings.setFilledBy(input.filledByInstaller() ? UserDefinedInput.FILLED_BY_INSTALLER : null);
                    return settings;
                })
                .toList();
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        UserDefinedInputSettings that = (UserDefinedInputSettings) o;
        return optional == that.optional && Objects.equals(id, that.id) && Objects.equals(description, that.description)
                && Objects.equals(filledBy, that.filledBy);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, description, optional, filledBy);
    }
}
