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
package com.redhat.devtools.lsp4ij.dap.configurations;

import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.execution.process.ProcessHandler;
import com.intellij.execution.runners.ExecutionEnvironment;
import com.intellij.execution.runners.ExecutionEnvironmentBuilder;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.JDOMUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.ui.table.TableView;
import com.intellij.util.ui.UIUtil;
import com.intellij.xdebugger.XDebugSession;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.breakpoints.DAPExceptionBreakpointsPanel;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptor;
import com.redhat.devtools.lsp4ij.dap.settings.UserDefinedDebugAdapterServerSettings;
import com.redhat.devtools.lsp4ij.dap.settings.UserDefinedDebugAdapterServerSettings.FilterItemSettings;
import org.eclipse.lsp4j.debug.ExceptionBreakpointsFilter;
import org.jdom.Element;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * The exception breakpoint filters which the debug sessions of a DAP run configuration without a debug adapter choose,
 * with their conditions, are kept in the run configuration, with which they are shared, copied, renamed and deleted,
 * and not under its name, the id of the descriptor of its sessions, in the settings of the IDE. Those which an LSP4IJ
 * before 0.31.0 kept under its name move into it when it is read (#2603). A run configuration with a debug adapter of
 * the IDE uses those which the settings keep under the id of its debug adapter until the user changes them in one of
 * its debug sessions (#2774).
 */
public class DAPRunConfigurationExceptionFiltersTest extends BasePlatformTestCase {

    private static final String NAME = "exception-filters.js";
    private static final String OTHER_NAME = "other-exception-filters.js";
    private static final String FIXTURE = "/dap/run-configuration-0.30.3.xml";

    private UserDefinedDebugAdapterServerDefinition debugAdapter;

    @Override
    protected void tearDown() throws Exception {
        try {
            // The settings are the application's, which the next tests share
            var settings = UserDefinedDebugAdapterServerSettings.getInstance();
            settings.removeSettings(NAME);
            settings.removeSettings(OTHER_NAME);
            if (debugAdapter != null) {
                DebugAdapterManager.getInstance().removeDebugAdapterServer(debugAdapter);
            }
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testTheFiltersWhichItsSessionsChooseAreStoredInTheRunConfiguration() throws Exception {
        var configuration = createConfiguration(NAME);
        var panel = exceptionBreakpointsOfASession(configuration);
        // As the DAP server gives them when it is initialized, and as the user then chooses them
        panel.refresh(filters());
        setEnabled(panel, "uncaught", true);
        setEnabled(panel, "caught", false);
        panel.setCondition("uncaught", "IllegalArgument");

        var stored = configuration.getOptions().getExceptionFilters();
        assertNotNull("the run configuration has them", stored);
        assertEquals(Map.of("uncaught", true, "caught", false), enabled(stored));
        assertEquals(Map.of("uncaught", "IllegalArgument"), stored.getExceptionBreakpointsFilterConditions());
        assertNull("the settings of the IDE keep none under its name",
                UserDefinedDebugAdapterServerSettings.getInstance().getFilterSettings(NAME));

        // The next session of the run configuration finds them, over the defaults of the DAP server
        var next = exceptionBreakpointsOfASession(configuration);
        assertEquals("IllegalArgument", next.getCondition("uncaught"));
        assertEquals(List.of("uncaught"), next.refresh(filters()).stream().map(ExceptionBreakpointsFilter::getFilter)
                .toList());

        // They are written with the run configuration, and read with it
        var element = new Element("configuration");
        configuration.writeExternal(element);
        String written = JDOMUtil.write(element);
        assertTrue("they are written: " + written, written.contains("<option name=\"exceptionFilters\">")
                && written.contains("IllegalArgument"));
        var read = read(NAME, element).getOptions().getExceptionFilters();
        assertNotNull("they are read", read);
        assertEquals(enabled(stored), enabled(read));
        assertEquals(stored.getExceptionBreakpointsFilterConditions(), read.getExceptionBreakpointsFilterConditions());

        // They aren't a setting of a debug adapter, which the editor removes when another debug adapter is chosen
        configuration.clearOwnDebugAdapterFields();
        assertSame(stored, configuration.getOptions().getExceptionFilters());
    }

    public void testARenamedRunConfigurationKeepsThem() throws Exception {
        var configuration = createConfiguration(NAME);
        exceptionBreakpointsOfASession(configuration).setCondition("uncaught", "IllegalArgument");

        configuration.setName(OTHER_NAME);

        assertEquals("IllegalArgument", exceptionBreakpointsOfASession(configuration).getCondition("uncaught"));
        var settings = UserDefinedDebugAdapterServerSettings.getInstance();
        assertNull(settings.getFilterSettings(NAME));
        assertNull(settings.getFilterSettings(OTHER_NAME));
    }

    public void testACopyOfTheRunConfigurationHasThemAsItsOwn() throws Exception {
        var configuration = createConfiguration(NAME);
        var panel = exceptionBreakpointsOfASession(configuration);
        panel.refresh(filters());
        panel.setCondition("uncaught", "IllegalArgument");

        // As Copy Configuration copies it, and as a run configuration is made from a file which another one debugs
        var clone = (DAPRunConfiguration) configuration.clone();
        clone.setName(OTHER_NAME);
        var copy = createConfiguration(OTHER_NAME);
        configuration.copyTo(copy);

        for (var copied : List.of(clone, copy)) {
            var copiedPanel = exceptionBreakpointsOfASession(copied);
            assertEquals("IllegalArgument", copiedPanel.getCondition("uncaught"));
            assertEquals(enabled(configuration.getOptions().getExceptionFilters()),
                    enabled(copied.getOptions().getExceptionFilters()));
            // A session of the copy changes its own only
            copiedPanel.setCondition("uncaught", "OutOfBounds");
            setEnabled(copiedPanel, "caught", false);
            assertEquals("IllegalArgument", exceptionBreakpointsOfASession(configuration).getCondition("uncaught"));
            assertEquals(Map.of("uncaught", false, "caught", true),
                    enabled(configuration.getOptions().getExceptionFilters()));
        }
    }

    public void testTheFiltersWhichTheSettingsKeepUnderItsNameMoveIntoItWhenItIsRead() throws Exception {
        var settings = UserDefinedDebugAdapterServerSettings.getInstance();
        var underItsName = filterSettings("uncaught", "IllegalArgument");
        settings.setFilterSettings(NAME, underItsName);

        // As an LSP4IJ before 0.31.0 stored it, with a copy of a debug adapter which isn't in the settings: it runs
        // with its own command, without a debug adapter
        var configuration = read(NAME, fixture());

        var taken = configuration.getOptions().getExceptionFilters();
        assertNotNull("the run configuration has them", taken);
        assertNotSame("a copy", underItsName, taken);
        assertNotSame("which shares no filter", underItsName.getExceptionBreakpointsFilters().iterator().next(),
                taken.getExceptionBreakpointsFilters().iterator().next());
        assertEquals(Map.of("uncaught", true), enabled(taken));
        assertEquals("IllegalArgument", exceptionBreakpointsOfASession(configuration).getCondition("uncaught"));
        assertSame("the settings keep them, for a run configuration of the same name in another project",
                underItsName, settings.getFilterSettings(NAME));
        assertTrue("it is still a copy of its debug adapter, which the migration converts",
                configuration.getOptions().isCopyOfDebugAdapter());

        // A run configuration which has its own ones keeps them when it is read again
        underItsName.setExceptionBreakpointsFilterConditions(new TreeMap<>(Map.of("uncaught", "OutOfBounds")));
        var element = new Element("configuration");
        configuration.writeExternal(element);
        assertEquals("IllegalArgument", read(NAME, element).getOptions().getExceptionFilters()
                .getExceptionBreakpointsFilterConditions().get("uncaught"));

        // A run configuration with a debug adapter doesn't take them: its sessions use those of its debug adapter
        // until the user changes them
        addDebugAdapter();
        var withDebugAdapter = createConfiguration(NAME);
        withDebugAdapter.setServerId(debugAdapter.getId());
        var stored = new Element("configuration");
        withDebugAdapter.writeExternal(stored);
        assertNull(read(NAME, stored).getOptions().getExceptionFilters());
    }

    public void testACopyOfTheFiltersHasTheirValuesAndSharesNothingWithThem() {
        var withoutLabel = new ExceptionBreakpointsFilter();
        withoutLabel.setFilter("all");
        withoutLabel.setDescription("All exceptions");
        withoutLabel.setConditionDescription("An expression");
        var settings = new FilterItemSettings();
        settings.setExceptionBreakpointsFilters(new ArrayList<>(List.of(filter("uncaught", false), withoutLabel)));
        settings.setExceptionBreakpointsFilterConditions(new TreeMap<>(Map.of("uncaught", "e.isFatal()")));

        var copy = settings.copy();

        // A filter without a label, as a DAP server which gave none has, whose setter refuses null, is copied too
        assertEquals(settings.getExceptionBreakpointsFilters(), copy.getExceptionBreakpointsFilters());
        assertEquals(settings.getExceptionBreakpointsFilterConditions(), copy.getExceptionBreakpointsFilterConditions());
        // The Exception Breakpoints tab of a debug session changes the filters which it shows in place
        copy.getExceptionBreakpointsFilters().iterator().next().setDefault_(true);
        copy.getExceptionBreakpointsFilterConditions().put("caught", "true");
        assertEquals(Boolean.FALSE, settings.getExceptionBreakpointsFilters().iterator().next().getDefault_());
        assertEquals(Map.of("uncaught", "e.isFatal()"), settings.getExceptionBreakpointsFilterConditions());
    }

    public void testARunConfigurationWithADebugAdapterHasItsOwnOnceTheUserChangesThem() throws Exception {
        var configuration = createConfigurationOfTheDebugAdapter(NAME);
        var settings = UserDefinedDebugAdapterServerSettings.getInstance();
        var panel = exceptionBreakpointsOfASession(configuration);
        panel.refresh(filters());
        assertNull("a session without a choice of the user doesn't change the run configuration",
                configuration.getOptions().getExceptionFilters());

        setEnabled(panel, "uncaught", true);
        panel.setCondition("uncaught", "IllegalArgument");
        // Also the next one, which the session changes in the filters which it shows
        setEnabled(panel, "caught", false);

        var own = configuration.getOptions().getExceptionFilters();
        assertEquals(Map.of("uncaught", true, "caught", false), enabled(own));
        assertEquals(Map.of("uncaught", "IllegalArgument"), own.getExceptionBreakpointsFilterConditions());
        assertNull(settings.getFilterSettings(NAME));
        // A run configuration without its own starts from the last choice for the debug adapter
        var other = createConfigurationOfTheDebugAdapter(OTHER_NAME);
        var otherPanel = exceptionBreakpointsOfASession(other);
        assertEquals("IllegalArgument", otherPanel.getCondition("uncaught"));
        assertEquals(List.of("uncaught"), otherPanel.refresh(filters()).stream()
                .map(ExceptionBreakpointsFilter::getFilter).toList());
        assertNull(other.getOptions().getExceptionFilters());

        // Its choice is its own, and the next one of the others without their own
        otherPanel.setCondition("uncaught", "OutOfBounds");
        setEnabled(otherPanel, "caught", true);
        assertEquals(Map.of("uncaught", true, "caught", true), enabled(other.getOptions().getExceptionFilters()));
        assertEquals("IllegalArgument", exceptionBreakpointsOfASession(configuration).getCondition("uncaught"));
        assertEquals(Map.of("uncaught", true, "caught", false),
                enabled(configuration.getOptions().getExceptionFilters()));
        assertEquals(Map.of("uncaught", "OutOfBounds"),
                settings.getFilterSettings(debugAdapter.getId()).getExceptionBreakpointsFilterConditions());

        // They are written with the run configuration, and read with it
        var element = new Element("configuration");
        configuration.writeExternal(element);
        assertEquals("IllegalArgument",
                exceptionBreakpointsOfASession(read(NAME, element)).getCondition("uncaught"));
    }

    public void testTwoSessionsOfOneDebugAdapterEachKeepTheFiltersWhichTheyShow() throws Exception {
        var first = createConfigurationOfTheDebugAdapter(NAME);
        var second = createConfigurationOfTheDebugAdapter(OTHER_NAME);
        var firstPanel = exceptionBreakpointsOfASession(first);
        firstPanel.refresh(filters());
        // Which starts after it, and replaces the filters which the settings keep by its own
        var secondPanel = exceptionBreakpointsOfASession(second);
        secondPanel.refresh(filters());

        setEnabled(firstPanel, "uncaught", true);
        setEnabled(secondPanel, "caught", false);

        assertEquals(Map.of("uncaught", true, "caught", true), enabled(first.getOptions().getExceptionFilters()));
        assertEquals(Map.of("uncaught", false, "caught", false), enabled(second.getOptions().getExceptionFilters()));
    }

    public void testTheFiltersChosenWithoutTheDebugAdapterOrWithAnotherOneAreNotThoseOfItsSessions() throws Exception {
        var configuration = createConfiguration(NAME);
        exceptionBreakpointsOfASession(configuration).setCondition("uncaught", "WithoutADebugAdapter");
        addDebugAdapter();
        configuration.setServerId(debugAdapter.getId());

        // As an LSP4IJ before 0.31.3 stored it too, which used those of the debug adapter
        var panel = exceptionBreakpointsOfASession(configuration);
        assertNull(panel.getCondition("uncaught"));
        panel.setCondition("uncaught", "WithTheDebugAdapter");
        assertEquals("WithTheDebugAdapter", exceptionBreakpointsOfASession(configuration).getCondition("uncaught"));

        var another = new UserDefinedDebugAdapterServerDefinition(UUID.randomUUID().toString(), "Another debug adapter",
                "node another.js", List.of(), List.of());
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(another);
        try {
            configuration.setServerId(another.getId());
            assertNull(exceptionBreakpointsOfASession(configuration).getCondition("uncaught"));
            // Which the run configuration still has once it uses the debug adapter again, as nothing was chosen since
            configuration.setServerId(debugAdapter.getId());
            assertEquals("WithTheDebugAdapter", exceptionBreakpointsOfASession(configuration).getCondition("uncaught"));
        } finally {
            DebugAdapterManager.getInstance().removeDebugAdapterServer(another);
        }

        configuration.setServerId(null);
        assertNull(exceptionBreakpointsOfASession(configuration).getCondition("uncaught"));
    }

    public void testASessionWithoutAChoiceDoesNotChangeTheFiltersOfTheRunConfiguration() throws Exception {
        var configuration = createConfigurationOfTheDebugAdapter(NAME);
        var panel = exceptionBreakpointsOfASession(configuration);
        panel.refresh(filters());
        // An edit of the condition which changes nothing
        panel.setCondition("uncaught", " ");
        assertNull(configuration.getOptions().getExceptionFilters());
        setEnabled(panel, "uncaught", true);
        var before = new Element("configuration");
        configuration.writeExternal(before);

        // As another version of the debug adapter gives them, without 'caught'
        var other = filter("uncaught", false);
        other.setLabel("Another label");
        var enabled = exceptionBreakpointsOfASession(configuration)
                .refresh(new ExceptionBreakpointsFilter[]{other, filter("new", false)});

        assertEquals(List.of("uncaught"), enabled.stream().map(ExceptionBreakpointsFilter::getFilter).toList());
        var after = new Element("configuration");
        configuration.writeExternal(after);
        assertEquals(JDOMUtil.write(before), JDOMUtil.write(after));
    }

    public void testAChoiceInASessionWhoseRunConfigurationUsesAnotherDebugAdapterMeanwhileIsNotOfThatOne()
            throws Exception {
        var configuration = createConfigurationOfTheDebugAdapter(NAME);
        var panel = exceptionBreakpointsOfASession(configuration);
        panel.refresh(filters());
        var another = new UserDefinedDebugAdapterServerDefinition(UUID.randomUUID().toString(), "Another debug adapter",
                "node another.js", List.of(), List.of());
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(another);
        try {
            configuration.setServerId(another.getId());

            // In the session which still runs with the first one
            panel.setCondition("uncaught", "OfTheFirstOne");

            assertNull(configuration.getOptions().getExceptionFilters());
            assertNull(exceptionBreakpointsOfASession(configuration).getCondition("uncaught"));
            // It is the last choice for the first one
            configuration.setServerId(debugAdapter.getId());
            assertEquals("OfTheFirstOne", exceptionBreakpointsOfASession(configuration).getCondition("uncaught"));
        } finally {
            DebugAdapterManager.getInstance().removeDebugAdapterServer(another);
        }
    }

    public void testADescriptorOfAPluginKeepsThemInTheRunConfigurationToo() {
        var configuration = createConfigurationOfTheDebugAdapter(NAME);
        var other = createConfigurationOfTheDebugAdapter(OTHER_NAME);

        descriptorOfAPlugin(configuration).keepExceptionFilterSettings(filterSettings("uncaught", "First"));
        descriptorOfAPlugin(other).keepExceptionFilterSettings(filterSettings("uncaught", "Second"));

        assertEquals(Map.of("uncaught", "First"), descriptorOfAPlugin(configuration).getExceptionFilterSettings()
                .getExceptionBreakpointsFilterConditions());
        assertEquals(Map.of("uncaught", "Second"), descriptorOfAPlugin(other).getExceptionFilterSettings()
                .getExceptionBreakpointsFilterConditions());

        // A run configuration which doesn't name its debug adapter, also as an older LSP4IJ stored it, uses those which
        // the settings keep, as before
        for (String noId : new String[]{null, UserDefinedDebugAdapterServerDefinition.NONE.getId()}) {
            var unnamed = createConfiguration("unnamed.js");
            unnamed.setServerId(noId);
            var kept = descriptorOfAPlugin(unnamed).getExceptionFilterSettings();
            assertEquals(Map.of("uncaught", "Second"), kept.getExceptionBreakpointsFilterConditions());
            descriptorOfAPlugin(unnamed).keepExceptionFilterSettings(kept);
            assertNull(unnamed.getOptions().getExceptionFilters());
            assertSame(kept, descriptorOfAPlugin(unnamed).getExceptionFilterSettings());
        }
    }

    /**
     * Returns the descriptor of a debug session of the given run configuration, as a plugin can write it: it extends
     * {@link DebugAdapterDescriptor}, rather than the descriptor which LSP4IJ uses by default.
     */
    private @NotNull DebugAdapterDescriptor descriptorOfAPlugin(@NotNull DAPRunConfiguration configuration) {
        return new DebugAdapterDescriptor(configuration.getOptions(), new ExecutionEnvironment(), debugAdapter) {
            @Override
            public ProcessHandler startServer() {
                throw new UnsupportedOperationException();
            }

            @Override
            public @NotNull Map<String, Object> getDapParameters() {
                return Map.of();
            }

            @Override
            public @Nullable FileType getFileType() {
                return null;
            }
        };
    }

    private @NotNull DAPRunConfiguration createConfigurationOfTheDebugAdapter(@NotNull String name) {
        if (debugAdapter == null) {
            addDebugAdapter();
        }
        var configuration = createConfiguration(name);
        configuration.setServerId(debugAdapter.getId());
        return configuration;
    }

    /**
     * Returns the Exception Breakpoints tab of a debug session of the given run configuration, with the descriptor
     * which its run creates, without a debug adapter which runs.
     */
    private @NotNull DAPExceptionBreakpointsPanel exceptionBreakpointsOfASession(
            @NotNull DAPRunConfiguration configuration) throws Exception {
        var executor = DefaultDebugExecutor.getDebugExecutorInstance();
        var environment = ExecutionEnvironmentBuilder.create(getProject(), executor, configuration).build();
        var state = (DAPCommandLineState) configuration.getState(executor, environment);
        assertNotNull(state);
        var session = (XDebugSession) Proxy.newProxyInstance(XDebugSession.class.getClassLoader(),
                new Class<?>[]{XDebugSession.class}, (proxy, method, args) -> null);
        var handler = state.getServerDescriptor().createBreakpointHandler(session, getProject());
        Disposer.register(getTestRootDisposable(), handler);
        return handler.getExceptionBreakpointsPanel();
    }

    /**
     * Checks or unchecks the given filter in the table of the given Exception Breakpoints tab, as the user does.
     */
    private static void setEnabled(@NotNull DAPExceptionBreakpointsPanel panel, @NotNull String filter,
                                   boolean enabled) {
        TableView<?> table = UIUtil.findComponentOfType(panel, TableView.class);
        assertNotNull(table);
        var model = table.getListTableModel();
        for (int row = 0; row < model.getRowCount(); row++) {
            if (model.getItem(row) instanceof ExceptionBreakpointsFilter item && filter.equals(item.getFilter())) {
                model.setValueAt(enabled, row, 0);
                return;
            }
        }
        fail("The tab has no filter " + filter);
    }

    private @NotNull DAPRunConfiguration createConfiguration(@NotNull String name) {
        var factory = DAPConfigurationType.getInstance().getConfigurationFactories()[0];
        var template = factory.createTemplateConfiguration(getProject());
        return (DAPRunConfiguration) factory.createConfiguration(name, template);
    }

    /**
     * Reads the given element into a new run configuration of the given name, as the platform reads a stored one.
     */
    private @NotNull DAPRunConfiguration read(@NotNull String name, @NotNull Element element) {
        var configuration = (DAPRunConfiguration) DAPConfigurationType.getInstance().getConfigurationFactories()[0]
                .createTemplateConfiguration(getProject());
        configuration.setName(name);
        configuration.readExternal(element);
        return configuration;
    }

    private void addDebugAdapter() {
        debugAdapter = new UserDefinedDebugAdapterServerDefinition(UUID.randomUUID().toString(),
                "Debug adapter with exception filters", "node adapter.js", List.of(), List.of());
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(debugAdapter);
    }

    /**
     * Returns the filters which a DAP server gives, with their defaults: 'uncaught', which supports a condition, off,
     * and 'caught' on.
     */
    private static ExceptionBreakpointsFilter @NotNull [] filters() {
        return new ExceptionBreakpointsFilter[]{filter("uncaught", false), filter("caught", true)};
    }

    private static @NotNull ExceptionBreakpointsFilter filter(@NotNull String id, boolean enabled) {
        var filter = new ExceptionBreakpointsFilter();
        filter.setFilter(id);
        filter.setLabel(id);
        filter.setDefault_(enabled);
        filter.setSupportsCondition(true);
        return filter;
    }

    /**
     * Returns the settings of the given enabled filter, with the given condition, as an LSP4IJ before 0.31.0 stored
     * those of the sessions of a run configuration without a debug adapter.
     */
    private static @NotNull FilterItemSettings filterSettings(@NotNull String id, @NotNull String condition) {
        var settings = new FilterItemSettings();
        settings.setExceptionBreakpointsFilters(new ArrayList<>(List.of(filter(id, true))));
        settings.setExceptionBreakpointsFilterConditions(new TreeMap<>(Map.of(id, condition)));
        return settings;
    }

    /**
     * Returns whether each of the given filters is on.
     */
    private static @NotNull Map<String, Boolean> enabled(@Nullable FilterItemSettings settings) {
        assertNotNull(settings);
        return settings.getExceptionBreakpointsFilters().stream()
                .collect(Collectors.toMap(ExceptionBreakpointsFilter::getFilter,
                        ExceptionBreakpointsFilter::getDefault_));
    }

    private static @NotNull Element fixture() throws Exception {
        try (InputStream stream = DAPRunConfigurationExceptionFiltersTest.class.getResourceAsStream(FIXTURE)) {
            assertNotNull("The fixture " + FIXTURE + " is on the class path", stream);
            return JDOMUtil.load(stream);
        }
    }
}
