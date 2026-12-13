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
package com.redhat.devtools.lsp4ij.dap;

import com.intellij.execution.configurations.ConfigurationTypeUtil;
import com.intellij.testFramework.LightPlatformTestCase;
import com.intellij.testFramework.LightVirtualFile;
import com.intellij.testFramework.LoggedErrorProcessor;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfiguration;
import com.redhat.devtools.lsp4ij.dap.definitions.DebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterServerListener;
import com.redhat.devtools.lsp4ij.dap.settings.UserDefinedDebugAdapterServerSettings;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * The debug adapters of {@link DebugAdapterManager} are kept in the order in which they were added: Debug from a file
 * uses the first one whose mappings match the file, which one added later, as a debug adapter which the migration of
 * the run configurations creates from another one (#2556), doesn't take over. A change handler of the settings which
 * fails doesn't keep the listeners of the manager from being told that a debug adapter was added.
 */
public class DebugAdapterManagerAddTest extends LightPlatformTestCase {

    // The files of the debug adapters of the tests
    private static final String FILE_EXTENSION = "dapaddtest";

    private final List<DebugAdapterServerDefinition> added = new ArrayList<>();

    @Override
    protected void tearDown() throws Exception {
        try {
            added.forEach(DebugAdapterManager.getInstance()::removeDebugAdapterServer);
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testTheDebugAdaptersAreInTheOrderInWhichTheyWereAdded() {
        // Not in the order of their ids or of their names
        var second = add("dap-add-test-b", "A second");
        var first = add("dap-add-test-c", "C first");
        var third = add("dap-add-test-a", "B third");
        DebugAdapterManager.getInstance().removeDebugAdapterServer(first);
        DebugAdapterManager.getInstance().addDebugAdapterServer(first);

        assertEquals(List.of(second, third, first), DebugAdapterManager.getInstance().getDebugAdapterServers().stream()
                .filter(added::contains)
                .toList());
    }

    public void testDebugFromAFileUsesTheFirstDebugAdapterWhichWasAdded() {
        // As the original debug adapter and the one which the migration creates from it, with the same mappings
        var original = add("dap-add-test-original-z", "Z original");
        var copy = add("dap-add-test-copy-a", "A original (main.dapaddtest)");
        var type = ConfigurationTypeUtil.findConfigurationType("DAPConfiguration");
        assertNotNull("The DAP run configuration type is registered", type);
        var configuration = (DAPRunConfiguration) type.getConfigurationFactories()[0]
                .createTemplateConfiguration(getProject());

        assertTrue(DebugAdapterManager.getInstance().prepareConfiguration(configuration,
                new LightVirtualFile("main." + FILE_EXTENSION, ""), getProject()));

        assertEquals(original.getId(), configuration.getServerId());
        assertFalse(copy.getId().equals(configuration.getServerId()));
    }

    public void testAChangeHandlerOfTheSettingsWhichFailsDoesNotStopTheNotification() {
        var settings = UserDefinedDebugAdapterServerSettings.getInstance();
        List<String> calls = new ArrayList<>();
        Runnable failing = () -> {
            calls.add("failing");
            throw new IllegalStateException("a change handler which fails");
        };
        Runnable next = () -> calls.add("next");
        List<DebugAdapterServerListener.AddedEvent> events = new ArrayList<>();
        DebugAdapterServerListener listener = new DebugAdapterServerListener() {
            @Override
            public void handleAdded(@NotNull DebugAdapterServerListener.AddedEvent event) {
                events.add(event);
            }

            @Override
            public void handleRemoved(@NotNull DebugAdapterServerListener.RemovedEvent event) {
            }

            @Override
            public void handleChanged(@NotNull DebugAdapterServerListener.ChangedEvent event) {
            }
        };
        settings.addChangeHandler(failing);
        settings.addChangeHandler(next);
        DebugAdapterManager.getInstance().addDebugAdapterServerListener(listener);
        var debugAdapter = new UserDefinedDebugAdapterServerDefinition("dap-add-test-handler", "Handler test",
                "dap-server", List.of(), List.of());
        try {
            // The error which the settings log, which would fail the test where its log is the one of the IDE
            LoggedErrorProcessor.executeWith(new LoggedErrorProcessor() {
                @Override
                public @NotNull Set<Action> processError(@NotNull String category, @NotNull String message,
                                                         String @NotNull [] details, @Nullable Throwable t) {
                    return EnumSet.noneOf(Action.class);
                }
            }, () -> {
                added.add(debugAdapter);
                DebugAdapterManager.getInstance().addDebugAdapterServer(debugAdapter);
            });
        } finally {
            settings.removeChangeHandler(failing);
            settings.removeChangeHandler(next);
            DebugAdapterManager.getInstance().removeDebugAdapterServerListener(listener);
        }

        assertEquals("the handler after the one which fails runs too", List.of("failing", "next"), calls);
        assertSize(1, events);
        assertEquals(List.of(debugAdapter), List.copyOf(events.get(0).serverDefinitions));
        assertNotNull("it is in the settings", settings.getSettings(debugAdapter.getId()));
    }

    private @NotNull UserDefinedDebugAdapterServerDefinition add(@NotNull String id, @NotNull String name) {
        var debugAdapter = new UserDefinedDebugAdapterServerDefinition(id, name, "dap-server", List.of(),
                List.of(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*." + FILE_EXTENSION),
                        null)));
        added.add(debugAdapter);
        DebugAdapterManager.getInstance().addDebugAdapterServer(debugAdapter);
        return debugAdapter;
    }
}
