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

import com.intellij.execution.RunManager;
import com.intellij.execution.RunnerAndConfigurationSettings;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.ProjectUtil;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.JDOMUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.HeavyPlatformTestCase;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.ServiceContainerUtil;
import com.intellij.util.xmlb.SkipDefaultsSerializationFilter;
import com.intellij.util.xmlb.XmlSerializer;
import com.intellij.xdebugger.XDebuggerUtil;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager.UpdateDebugAdapterServerRequest;
import com.redhat.devtools.lsp4ij.dap.breakpoints.DAPBreakpointType;
import com.redhat.devtools.lsp4ij.dap.definitions.DebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.settings.UserDefinedDebugAdapterServerSettings;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.jdom.Element;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static com.redhat.devtools.lsp4ij.dap.DAPIJUtils.getFilePath;

/**
 * Debug from a file, for a file without a saved run configuration, chooses a debug adapter which the migration of the
 * DAP run configurations created (#2556) as a copy of a debug adapter only when no other debug adapter matches the file,
 * also after a restart, when the settings load the debug adapters in the order of their ids, which may put it first
 * (#2610), and never one which it made from a run configuration without a debug adapter, whose command may be one for
 * that run only (#2731). A run configuration which refers to it by its id uses it as before.
 */
public class DAPMigrationDebugFromAFileTest extends HeavyPlatformTestCase {

    // The files of the debug adapters of the tests, which no other debug adapter matches
    private static final String FILE_EXTENSION = "dapmigrationfile";
    // The files which only the mappings of the run configuration of the tests match
    private static final String OWN_FILE_EXTENSION = "dapmigrationown";
    // The files which only the mappings of a run configuration without a debug adapter match
    private static final String NONE_FILE_EXTENSION = "dapmigrationnone";
    // The files which only the mappings of the run configuration of a copy of a debug adapter without an installer match
    private static final String NO_INSTALLER_FILE_EXTENSION = "dapmigrationnoinstaller";

    private static final String INSTALLER = "{\"name\": \"DAP migration test\"}";
    // The property which tells a debug adapter which the migration made from a run configuration without one, which
    // LSP4IJ 0.31.0 didn't store
    private static final String CREATED_FROM_RUN_CONFIGURATION = "createdFromRunConfigurationWithoutDebugAdapter";

    // The ids which the settings load before, and after, the random UUID of a debug adapter which the migration creates
    private static final String FIRST_ID = "00000000-0000-0000-0000-000000000000";
    private static final String LAST_ID = "ffffffff-ffff-ffff-ffff-ffffffffffff";

    private static final String COMMAND = "node dap-migration-test.js";
    private static final String OTHER_COMMAND = "node dap-migration-test-of-the-run-configuration.js";

    private Set<String> debugAdaptersBefore;
    private final List<RunnerAndConfigurationSettings> added = new ArrayList<>();
    // Restores the settings and the debug adapters of the application, which a restart of a test replaced
    private Disposable restarted;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        // The directory of the project, which isn't on disk until it is created
        getOrCreateProjectBaseDir();
        debugAdaptersBefore = DebugAdapterManager.getInstance().getDebugAdapterServers().stream()
                .map(DebugAdapterServerDefinition::getId)
                .collect(Collectors.toSet());
        restarted = Disposer.newDisposable(getTestRootDisposable(), "restarted debug adapters");
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            // The real services first, so that the cleanup below runs against them, also if this fails
            try {
                Disposer.dispose(restarted);
            } catch (Throwable e) {
                addSuppressedException(e);
            }
            DAPRunConfigurationMigration.getInstance(getProject()).reset();
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            var runManager = RunManager.getInstance(getProject());
            added.forEach(runManager::removeConfiguration);
            // The debug adapters of the test, and those which the migration created
            DebugAdapterManager.getInstance().getDebugAdapterServers().stream()
                    .filter(debugAdapter -> !debugAdaptersBefore.contains(debugAdapter.getId()))
                    .toList()
                    .forEach(DebugAdapterManager.getInstance()::removeDebugAdapterServer);
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testDebugFromAFileChoosesTheDebugAdapterOfTheUserWhichTheSettingsLoadFirst() throws Exception {
        assertDebugFromAFileChoosesTheDebugAdapterOfTheUser(FIRST_ID);
    }

    public void testDebugFromAFileChoosesTheDebugAdapterOfTheUserWhichTheSettingsLoadAfterTheCreatedOne()
            throws Exception {
        assertDebugFromAFileChoosesTheDebugAdapterOfTheUser(LAST_ID);
    }

    public void testDebugFromAFileChoosesADebugAdapterWhichTheMigrationCreatedForAFileWhichOnlyItMatches()
            throws Exception {
        var original = addDebugAdapter(LAST_ID);
        var file = createFile("main." + FILE_EXTENSION);
        // The run configuration's own mappings, which its debug adapter hasn't: the created one has both
        var settings = createCopy(original, file);
        configuration(settings).setServerMappings(List.of(pattern(OWN_FILE_EXTENSION)));
        var created = migrate(settings);
        var own = createFile("own." + OWN_FILE_EXTENSION);

        assertEquals(created.getId(), debugFromAFile(own).getServerId());

        restart();

        assertTrue("the debug adapter which the migration created debugs it, as no other one does",
                DebugAdapterManager.getInstance().isDebuggableFile(own, getProject()));
        assertEquals(created.getId(), debugFromAFile(own).getServerId());
        // The others still go to the debug adapter of the user
        assertEquals(original.getId(), debugFromAFile(createFile("other." + FILE_EXTENSION)).getServerId());
    }

    public void testDebugFromAFileDoesNotChooseADebugAdapterWhichTheMigrationMadeFromARunConfigurationWithoutOne()
            throws Exception {
        // As a plugin creates one for one run, with the command of that run (#2731)
        var file = createFile("main." + NONE_FILE_EXTENSION);
        var settings = withoutDebugAdapter(file);
        var created = migrate(settings);
        assertTrue(created.isCreatedFromRunConfigurationWithoutDebugAdapter());
        var other = createFile("other." + NONE_FILE_EXTENSION);

        assertDebugsOnlyTheRunConfigurationWhichRefersToIt(created, settings, file, other);

        restart();

        var loaded = DebugAdapterManager.getInstance().getDebugAdapterServerById(created.getId());
        assertInstanceOf(loaded, UserDefinedDebugAdapterServerDefinition.class);
        assertTrue("the settings keep from what the migration made it",
                ((UserDefinedDebugAdapterServerDefinition) loaded).isCreatedFromRunConfigurationWithoutDebugAdapter());
        assertDebugsOnlyTheRunConfigurationWhichRefersToIt(loaded, settings, file, other);
    }

    public void testADebugAdapterWhichLsp4ij0310CreatedIsToldFromItsInstaller() throws Exception {
        // A copy of a debug adapter with an installer, which it has too
        var original = addDebugAdapter(FIRST_ID, INSTALLER);
        var copySettings = createCopy(original, createFile("main." + FILE_EXTENSION));
        configuration(copySettings).setServerMappings(List.of(pattern(OWN_FILE_EXTENSION)));
        var copy = migrate(copySettings);
        assertEquals(INSTALLER, copy.getInstallerConfiguration());
        // One made from a run configuration without a debug adapter, which the migration gives no installer
        var noneFile = createFile("main." + NONE_FILE_EXTENSION);
        var noneSettings = withoutDebugAdapter(noneFile);
        var made = migrate(noneSettings);
        assertNull(made.getInstallerConfiguration());
        // A copy of a debug adapter without an installer, which has none either
        var withoutInstaller = addDebugAdapter(LAST_ID, null);
        var withoutInstallerSettings = createCopy(withoutInstaller, createFile("main." + FILE_EXTENSION));
        configuration(withoutInstallerSettings).setServerMappings(List.of(pattern(NO_INSTALLER_FILE_EXTENSION)));
        var copyWithoutInstaller = migrate(withoutInstallerSettings);

        // As LSP4IJ 0.31.0 stored them, without saying from what the migration made them
        restart(true);

        var manager = DebugAdapterManager.getInstance();
        var settings = UserDefinedDebugAdapterServerSettings.getInstance();
        assertTold(copy, false);
        assertTold(made, true);
        // Taken for one made from a run configuration: Debug from a file chooses the debug adapter which it copied for
        // the files of its mappings, and none for the other files, as before LSP4IJ 0.31.0
        assertTold(copyWithoutInstaller, true);
        assertEquals(copy.getId(), debugFromAFile(createFile("own." + OWN_FILE_EXTENSION)).getServerId());
        assertNoDebugFromAFile(createFile("other." + NONE_FILE_EXTENSION));
        assertNoDebugFromAFile(createFile("other." + NO_INSTALLER_FILE_EXTENSION));
        // Their run configurations still use them
        assertSame(manager.getDebugAdapterServerById(made.getId()),
                configuration(noneSettings).getOptions().getDebugAdapterServer());
        assertEquals(made.getId(), debugFromAFile(noneFile).getServerId());
        assertSame(manager.getDebugAdapterServerById(copyWithoutInstaller.getId()),
                configuration(withoutInstallerSettings).getOptions().getDebugAdapterServer());

        // Stored with what they were told, from the next save on, also once they get an installer
        for (var debugAdapter : List.of(copy, made, copyWithoutInstaller)) {
            assertNotNull(settings.getSettings(debugAdapter.getId())
                    .getCreatedFromRunConfigurationWithoutDebugAdapter());
        }
        settings.getSettings(made.getId()).setInstallerConfiguration(INSTALLER);
        assertEquals(Boolean.TRUE, saveAndLoad(false).getSettings(made.getId())
                .getCreatedFromRunConfigurationWithoutDebugAdapter());
    }

    /**
     * Asserts that the given debug adapter, which the migration made from the given run configuration without a debug
     * adapter, of the given file, debugs only the run configurations which refer to it: Debug from a file doesn't
     * choose it for another file which its mappings match, but copies the run configuration for its file, and
     * breakpoints can be put in the files of its mappings, which the run configuration debugs, as before LSP4IJ 0.31.0.
     */
    private void assertDebugsOnlyTheRunConfigurationWhichRefersToIt(@NotNull DebugAdapterServerDefinition debugAdapter,
                                                                  @NotNull RunnerAndConfigurationSettings settings,
                                                                  @NotNull VirtualFile file,
                                                                  @NotNull VirtualFile other) {
        var manager = DebugAdapterManager.getInstance();
        assertNoDebugFromAFile(other);
        assertFalse("no debug adapter debugs it", manager.isDebuggableFile(other, getProject()));
        var breakpointType = XDebuggerUtil.getInstance().findBreakpointType(DAPBreakpointType.class);
        assertNotNull(breakpointType);
        assertTrue("its run configuration debugs it", manager.isDebuggableFile(other, breakpointType, getProject()));
        var configuration = configuration(settings);
        assertSame(debugAdapter, configuration.getOptions().getDebugAdapterServer());
        assertEquals(OTHER_COMMAND, configuration.getOptions().getRunCommand());
        assertEquals(debugAdapter.getId(), debugFromAFile(file).getServerId());
    }

    /**
     * Asserts that the settings tell the debug adapter which LSP4IJ 0.31.0 stored as made from a run configuration
     * without a debug adapter, or not.
     */
    private static void assertTold(@NotNull UserDefinedDebugAdapterServerDefinition debugAdapter,
                                   boolean createdFromRunConfiguration) {
        var loaded = DebugAdapterManager.getInstance().getDebugAdapterServerById(debugAdapter.getId());
        assertInstanceOf(loaded, UserDefinedDebugAdapterServerDefinition.class);
        var userDefined = (UserDefinedDebugAdapterServerDefinition) loaded;
        assertTrue(userDefined.isCreatedByMigration());
        assertEquals(debugAdapter.getDisplayName(), createdFromRunConfiguration,
                userDefined.isCreatedFromRunConfigurationWithoutDebugAdapter());
    }

    /**
     * Asserts that Debug from a file chooses the debug adapter of the user, with the given id, rather than the one
     * which the migration created from it, with the same mappings, for a file without a saved run configuration, before
     * and after a restart, and once the created one is edited in the settings, while the run configuration which refers
     * to the created one uses it.
     */
    private void assertDebugFromAFileChoosesTheDebugAdapterOfTheUser(@NotNull String id) throws Exception {
        var original = addDebugAdapter(id);
        var file = createFile("main." + FILE_EXTENSION);
        var settings = createCopy(original, file);
        var created = migrate(settings);
        var other = createFile("other." + FILE_EXTENSION);

        assertEquals(original.getId(), debugFromAFile(other).getServerId());

        // Edited in the settings, as the settings page applies it
        DebugAdapterManager.getInstance().updateServerDefinition(new UpdateDebugAdapterServerRequest(
                created, "Edited", created.getUrl(), created.getUserEnvironmentVariables(),
                created.isIncludeSystemEnvironmentVariables(), created.getCommandLine(), created.getConnectTimeout(),
                created.getDebugServerReadyPattern(), created.getLanguageMappings(), created.getFileTypeMappings(),
                created.getLaunchConfigurations(), created.getAttachAddress(), created.getAttachPort(),
                created.isAttachStartServer(), created.getInstallerConfiguration()), true);
        assertTrue("editing it keeps that the migration created it", created.isCreatedByMigration());

        restart();

        var loaded = DebugAdapterManager.getInstance().getDebugAdapterServers().stream()
                .map(DebugAdapterServerDefinition::getId)
                .filter(loadedId -> loadedId.equals(original.getId()) || loadedId.equals(created.getId()))
                .toList();
        assertEquals("the settings load the debug adapters by id",
                FIRST_ID.equals(id) ? List.of(original.getId(), created.getId())
                        : List.of(created.getId(), original.getId()),
                loaded);
        var loadedCreated = DebugAdapterManager.getInstance().getDebugAdapterServerById(created.getId());
        assertInstanceOf(loadedCreated, UserDefinedDebugAdapterServerDefinition.class);
        assertTrue("the settings keep that the migration created it",
                ((UserDefinedDebugAdapterServerDefinition) loadedCreated).isCreatedByMigration());
        assertEquals("Edited", loadedCreated.getDisplayName());
        var loadedOriginal = DebugAdapterManager.getInstance().getDebugAdapterServerById(original.getId());
        assertInstanceOf(loadedOriginal, UserDefinedDebugAdapterServerDefinition.class);
        assertFalse(((UserDefinedDebugAdapterServerDefinition) loadedOriginal).isCreatedByMigration());

        assertEquals(original.getId(), debugFromAFile(other).getServerId());

        // The run configuration which refers to the created one uses it, and Debug from its file copies it
        var configuration = configuration(settings);
        assertSame(loadedCreated, configuration.getOptions().getDebugAdapterServer());
        assertEquals(OTHER_COMMAND, configuration.getOptions().getRunCommand());
        assertEquals(created.getId(), debugFromAFile(file).getServerId());
    }

    /**
     * Restarts the IDE as far as the debug adapters go: the settings are saved as the storage of the application saves
     * them, and loaded by new settings, from which a new {@link DebugAdapterManager} loads the debug adapters, in the
     * order of the settings. They replace those of the application until the test ends.
     */
    private void restart() throws Exception {
        restart(false);
    }

    /**
     * Restarts the IDE as {@link #restart()} does, with the settings saved as LSP4IJ 0.31.0 saved them, without saying
     * from what the migration made a debug adapter, if asked.
     */
    private void restart(boolean storedBy0310) throws Exception {
        var settings = saveAndLoad(storedBy0310);
        var application = ApplicationManager.getApplication();
        ServiceContainerUtil.replaceService(application, UserDefinedDebugAdapterServerSettings.class, settings,
                restarted);
        // Created once the settings are replaced, which it loads from
        ServiceContainerUtil.replaceService(application, DebugAdapterManager.class, new DebugAdapterManager(),
                restarted);
    }

    /**
     * Returns new settings which loaded what the settings of the application save, as the storage of the application
     * saves them, and as LSP4IJ 0.31.0 saved them, without saying from what the migration made a debug adapter, if
     * asked.
     */
    private static @NotNull UserDefinedDebugAdapterServerSettings saveAndLoad(boolean storedBy0310) throws Exception {
        Element saved = XmlSerializer.serialize(UserDefinedDebugAdapterServerSettings.getInstance().getState(),
                new SkipDefaultsSerializationFilter());
        if (storedBy0310) {
            assertTrue("LSP4IJ 0.31.1 saves it", remove(saved, CREATED_FROM_RUN_CONFIGURATION) > 0);
        }
        var settings = new UserDefinedDebugAdapterServerSettings();
        settings.loadState(XmlSerializer.deserialize(JDOMUtil.load(JDOMUtil.write(saved)),
                UserDefinedDebugAdapterServerSettings.MyState.class));
        return settings;
    }

    /**
     * Removes the elements of the given name, as the options of a bean, from the given element and its children.
     *
     * @return the number of elements removed.
     */
    private static int remove(@NotNull Element element, @NotNull String name) {
        int removed = 0;
        for (var child : List.copyOf(element.getChildren())) {
            if (name.equals(child.getAttributeValue("name"))) {
                child.detach();
                removed++;
            } else {
                removed += remove(child, name);
            }
        }
        return removed;
    }

    /**
     * Adds a debug adapter of the user, with the given id, which debugs the files of the tests.
     */
    private static @NotNull UserDefinedDebugAdapterServerDefinition addDebugAdapter(@NotNull String id) {
        return addDebugAdapter(id, null);
    }

    /**
     * Adds a debug adapter of the user, with the given id and installer, which debugs the files of the tests.
     */
    private static @NotNull UserDefinedDebugAdapterServerDefinition addDebugAdapter(@NotNull String id,
                                                                                    @Nullable String installer) {
        var debugAdapter = new UserDefinedDebugAdapterServerDefinition(id, "DAP migration test", COMMAND, List.of(),
                new ArrayList<>(List.of(pattern(FILE_EXTENSION))));
        debugAdapter.setInstallerConfiguration(installer);
        DebugAdapterManager.getInstance().addDebugAdapterServer(debugAdapter);
        return debugAdapter;
    }

    /**
     * Creates a run configuration of the given file as an LSP4IJ before 0.31.0 stored it, with a copy of the given
     * debug adapter whose command differs, which the migration converts to a debug adapter which it creates.
     */
    private @NotNull RunnerAndConfigurationSettings createCopy(
            @NotNull UserDefinedDebugAdapterServerDefinition debugAdapter,
            @NotNull VirtualFile file) {
        var settings = RunManager.getInstance(getProject()).createConfiguration(file.getName(),
                DAPConfigurationType.getInstance().getConfigurationFactories()[0]);
        var configuration = configuration(settings);
        configuration.getOptions().setCopyOfDebugAdapter();
        configuration.setServerId(debugAdapter.getId());
        configuration.setFile(getFilePath(file));
        configuration.setCommand(OTHER_COMMAND);
        return settings;
    }

    /**
     * Creates a run configuration of the given file as an LSP4IJ before 0.31.0 stored it without a debug adapter, with
     * a command of its own and its mappings, as a plugin creates one for one run, which the migration converts to a
     * debug adapter made from its values.
     */
    private @NotNull RunnerAndConfigurationSettings withoutDebugAdapter(@NotNull VirtualFile file) {
        var settings = RunManager.getInstance(getProject()).createConfiguration(file.getName(),
                DAPConfigurationType.getInstance().getConfigurationFactories()[0]);
        var configuration = configuration(settings);
        configuration.getOptions().setCopyOfDebugAdapter();
        configuration.setServerId(null);
        configuration.setFile(getFilePath(file));
        configuration.setCommand(OTHER_COMMAND);
        configuration.setServerMappings(List.of(pattern(NONE_FILE_EXTENSION)));
        return settings;
    }

    /**
     * Migrates the run configuration, saves it, and returns the debug adapter which the migration created for it.
     */
    private @NotNull UserDefinedDebugAdapterServerDefinition migrate(@NotNull RunnerAndConfigurationSettings settings) {
        var created = DAPRunConfigurationMigration.getInstance(getProject()).migrate(List.of(settings)).created();
        assertSize(1, created.keySet());
        var debugAdapter = created.keySet().iterator().next();
        assertTrue(debugAdapter.isCreatedByMigration());
        assertEquals(debugAdapter.getId(), configuration(settings).getServerId());
        // Saved once it is converted, so that Debug from its file copies it
        RunManager.getInstance(getProject()).addConfiguration(settings);
        added.add(settings);
        return debugAdapter;
    }

    /**
     * Returns the run configuration which Debug from a file creates for the given file, as the run configuration
     * producer prepares it.
     */
    private @NotNull DAPRunConfiguration debugFromAFile(@NotNull VirtualFile file) {
        var configuration = configuration(RunManager.getInstance(getProject()).createConfiguration("test",
                DAPConfigurationType.getInstance().getConfigurationFactories()[0]));
        assertTrue("a debug adapter of the tests debugs " + file.getName(),
                DebugAdapterManager.getInstance().prepareConfiguration(configuration, file, getProject()));
        return configuration;
    }

    /**
     * Asserts that Debug from a file creates no run configuration for the given file.
     */
    private void assertNoDebugFromAFile(@NotNull VirtualFile file) {
        var configuration = configuration(RunManager.getInstance(getProject()).createConfiguration("test",
                DAPConfigurationType.getInstance().getConfigurationFactories()[0]));
        assertFalse("no debug adapter debugs " + file.getName(),
                DebugAdapterManager.getInstance().prepareConfiguration(configuration, file, getProject()));
    }

    private @NotNull VirtualFile createFile(@NotNull String name) throws Exception {
        VirtualFile directory = ProjectUtil.guessProjectDir(getProject());
        assertNotNull("The project has a directory", directory);
        VirtualFile file = directory.findChild(name);
        return file != null ? file : createChildData(directory, name);
    }

    private static @NotNull DAPRunConfiguration configuration(@NotNull RunnerAndConfigurationSettings settings) {
        return (DAPRunConfiguration) settings.getConfiguration();
    }

    private static @NotNull ServerMappingSettings pattern(@NotNull String extension) {
        return ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*." + extension), null);
    }
}
