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

import com.intellij.openapi.options.ConfigurationException;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.ui.ErrorLabel;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import org.jetbrains.annotations.NotNull;

import javax.swing.JTextField;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * The names which a new or a renamed language server can't take, as another one has them (#2770).
 */
public class LanguageServerNamesTest extends BasePlatformTestCase {

    private final List<UserDefinedLanguageServerDefinition> added = new ArrayList<>();

    @Override
    protected void tearDown() throws Exception {
        try {
            added.forEach(definition -> LanguageServersRegistry.getInstance().removeServerDefinition(getProject(), definition));
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testANameWhichALanguageServerHasGetsTheFirstNumberWhichNoneHas() {
        assertEquals("CSS Language Server", LanguageServerNames.unique("CSS Language Server", Set.of()));
        assertEquals("CSS Language Server", LanguageServerNames.unique(" CSS Language Server ", Set.of("Other")));
        assertEquals("CSS Language Server (2)",
                LanguageServerNames.unique("CSS Language Server", Set.of("CSS Language Server")));
        assertEquals("CSS Language Server (3)", LanguageServerNames.unique("CSS Language Server",
                Set.of("CSS Language Server", "CSS Language Server (2)")));
        assertEquals("", LanguageServerNames.unique(null, Set.of("")));
        assertEquals("", LanguageServerNames.unique("  ", Set.of("")));
    }

    public void testTheNamesOfTheLanguageServerOfTheGivenIdAreNotTaken() {
        // A language server of the IDE and its copy in the project, which has its id and its name (#2588)
        String copiedId = UUID.randomUUID().toString();
        var copied = definition(copiedId, "Copied");
        var copy = definition(copiedId, "Copied");
        var other = definition(UUID.randomUUID().toString(), " Other ");

        assertEquals(Set.of("Copied", "Other"), LanguageServerNames.takenBy(Stream.of(copied, copy, other), null));
        assertEquals(Set.of("Other"), LanguageServerNames.takenBy(Stream.of(copied, copy, other), copiedId));
    }

    public void testTheNamesOfTheLanguageServersOfTheIdeAreTaken() {
        var first = add("Names test first");

        assertTrue(LanguageServerNames.takenIn(getProject(), null).contains("Names test first"));
        assertFalse(LanguageServerNames.takenIn(getProject(), first.getId()).contains("Names test first"));
    }

    public void testTheSettingsPageRefusesTheNameOfAnotherLanguageServer() throws ConfigurationException {
        add("Names test first");
        var second = add("Names test second");
        var configurable = new LanguageServerConfigurable(second, () -> {}, getProject());

        try {
            configurable.checkName("Names test first");
            fail("the page took the name of another language server");
        } catch (ConfigurationException e) {
            assertEquals(LanguageServerBundle.messagePlain("new.language.server.dialog.validation.serverName.taken",
                    "Names test first"), e.getLocalizedMessage());
        }
        // Its own name, and one which no language server has
        configurable.checkName("Names test second");
        configurable.checkName("Names test third");
    }

    public void testANameOfAnotherLanguageServerTypedOnTheSettingsPageIsNotTaken() {
        add("Names test first");
        var second = add("Names test second");
        var configurable = new LanguageServerConfigurable(second, () -> {}, getProject());
        var component = configurable.createComponent();
        try {
            JTextField nameField = UIUtil.findComponentsOfType(component, JTextField.class).stream()
                    .filter(field -> "Names test second".equals(field.getText()))
                    .findFirst()
                    .orElseThrow();

            nameField.setText("Names test first");

            // The label of the field tells why, with a wave under it, and the language server keeps its name
            assertEquals("Names test second", second.getDisplayName());
            var errorLabel = UIUtil.findComponentOfType(component, ErrorLabel.class);
            assertNotNull(errorLabel);
            assertEquals(LanguageServerBundle.messagePlain("new.language.server.dialog.validation.serverName.taken",
                    "Names test first"), errorLabel.getToolTipText());

            nameField.setText("Names test renamed");

            assertEquals("Names test renamed", second.getDisplayName());
            assertNull(errorLabel.getToolTipText());
        } finally {
            configurable.disposeUIResources();
        }
    }

    private @NotNull UserDefinedLanguageServerDefinition add(@NotNull String name) {
        var definition = definition(UUID.randomUUID().toString(), name);
        LanguageServersRegistry.getInstance().addServerDefinition(getProject(), definition, List.of());
        added.add(definition);
        return definition;
    }

    private static @NotNull UserDefinedLanguageServerDefinition definition(@NotNull String id, @NotNull String name) {
        return new UserDefinedLanguageServerDefinition(id, null, name, null, null, "server --stdio", null, Map.of(),
                false, null, false, null, null, null, null, null, null);
    }
}
