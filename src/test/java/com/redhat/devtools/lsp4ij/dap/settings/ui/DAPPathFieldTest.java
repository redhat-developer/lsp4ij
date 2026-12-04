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
package com.redhat.devtools.lsp4ij.dap.settings.ui;

import com.intellij.execution.RunManager;
import com.intellij.execution.configurations.ConfigurationTypeUtil;
import com.intellij.openapi.fileChooser.ex.FileLookup;
import com.intellij.openapi.fileChooser.ex.FileTextFieldUtil;
import com.intellij.openapi.fileChooser.ex.LocalFsFinder;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfiguration;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPSettingsEditor;
import org.jetbrains.annotations.NotNull;

import javax.swing.JLabel;
import java.awt.event.FocusEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * Tests the {@code File} and {@code Working directory} fields of the DAP run configuration editor: their browse
 * buttons open IntelliJ's file chooser, not the native dialog of macOS and Windows, at the path in the field, resolved
 * as the run configuration resolves it, or at the directory which a relative path is relative to when the field is
 * empty: the working directory, or the project's directory. Their path completion completes a relative path from that
 * directory, not from the user's home directory. That it shows while the user types can't be tested here: as IntelliJ's
 * own, it is installed only in a UI.
 */
public class DAPPathFieldTest extends BasePlatformTestCase {

    private DAPSettingsEditor editor;
    private Path directory;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        editor = new DAPSettingsEditor(getProject());
        Disposer.register(getTestRootDisposable(), editor);
        editor.resetFrom(create());
        // In the temporary directory of the test, whose path is canonical, as the VFS names the files and as a user
        // types them. The temporary directory of the JVM can have another name: on Windows a short 8.3 name, such as
        // C:\Users\RUNNER~1, which the VFS names with its long name, and IntelliJ's path completion then finds no file
        directory = FileUtil.createTempDirectory("dap-path-field", null).toPath();
        Path created = directory;
        Disposer.register(getTestRootDisposable(), () -> FileUtil.delete(created.toFile()));
        Files.createDirectories(directory.resolve("sub"));
        Files.writeString(directory.resolve("sub").resolve("index.js"), "");
        // The VFS knows the files, which the browse button finds without refreshing it
        assertNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(directory.resolve("sub").resolve("index.js")));
    }

    public void testTheBrowseButtonsOpenIntelliJsFileChooser() {
        var file = file().getFileChooserDescriptor();
        assertTrue("the File chooser must be IntelliJ's", file.isForcedToUseIdeaFileChooser());
        assertTrue(file.isChooseFiles());
        // a program to debug can be a folder, such as a Go package
        assertTrue(file.isChooseFolders());

        var workingDirectory = workingDirectory().getFileChooserDescriptor();
        assertTrue("the Working directory chooser must be IntelliJ's", workingDirectory.isForcedToUseIdeaFileChooser());
        assertFalse(workingDirectory.isChooseFiles());
        assertTrue(workingDirectory.isChooseFolders());
    }

    public void testAnEmptyFileOpensTheChooserInTheWorkingDirectory() {
        workingDirectory().setText(directory.toString());

        assertEquals(directory.toString(), file().getDirectory());
        assertEquals(find(directory), file().getInitialFile());
    }

    public void testARelativeFileOpensTheChooserAtItInTheWorkingDirectory() {
        workingDirectory().setText(directory.toString());

        file().setText("sub/index.js");
        assertEquals(find(directory.resolve("sub").resolve("index.js")), file().getInitialFile());

        // a file which doesn't exist yet: at the closest of its folders which does
        file().setText("sub/missing.js");
        assertEquals(find(directory.resolve("sub")), file().getInitialFile());
    }

    public void testAnAbsoluteFileOpensTheChooserAtIt() {
        file().setText(directory.resolve("sub").resolve("index.js").toString());

        assertEquals(find(directory.resolve("sub").resolve("index.js")), file().getInitialFile());
    }

    public void testWithoutAWorkingDirectoryARelativeFileIsInTheProjectDirectory() {
        String projectDirectory = getProject().getBasePath();

        assertEquals(projectDirectory, file().getDirectory());
        assertEquals(projectDirectory, workingDirectory().getDirectory());
    }

    public void testARelativeWorkingDirectoryIsInTheProjectDirectory() {
        String projectDirectory = getProject().getBasePath();
        assertNotNull(projectDirectory);

        workingDirectory().setText("sub");

        // the directory of a relative File, as the run configuration resolves it
        assertEquals(Path.of(projectDirectory).resolve("sub").normalize().toString(), file().getDirectory());
        // a relative working directory itself stays relative to the project's directory
        assertEquals(projectDirectory, workingDirectory().getDirectory());
    }

    public void testTheWorkingDirectoryOpensTheChooserAtIt() {
        workingDirectory().setText(directory.resolve("sub").toString());

        assertEquals(find(directory.resolve("sub")), workingDirectory().getInitialFile());
    }

    public void testTheInitialPathIsTheTextResolvedOrElseTheDirectory() {
        String base = directory.toString();

        assertEquals(base, DAPPathField.getInitialPath(null, base));
        assertEquals(base, DAPPathField.getInitialPath("  ", base));
        assertNull(DAPPathField.getInitialPath("", null));
        assertEquals(directory.resolve("sub").resolve("index.js").toString(), DAPPathField.getInitialPath("sub/index.js", base));
        // without a directory, a relative path has nowhere to open
        assertNull(DAPPathField.findClosestExisting("sub/index.js"));
    }

    public void testARelativeFileCompletesFromTheWorkingDirectory() {
        workingDirectory().setText(directory.toString());
        focus(file());

        String separator = file().getCompletionFinder().getSeparator();
        assertEquals(List.of("sub"), complete(file(), "su"));
        assertEquals(List.of("index.js"), complete(file(), "sub" + separator + "in"));
    }

    public void testWithoutAWorkingDirectoryARelativeFileCompletesFromTheProjectDirectory() {
        String projectDirectory = getProject().getBasePath();
        assertNotNull(projectDirectory);
        focus(file());

        assertEquals(Path.of(projectDirectory).resolve("index.js").toAbsolutePath().toString(),
                file().getCompletionFinder().normalize("index.js"));
    }

    public void testTheFileCompletesFromTheWorkingDirectoryOfTheMomentItGetsTheFocus() {
        focus(file());
        workingDirectory().setText(directory.toString());
        // the user moves from the Working directory to the File
        focus(file());

        assertEquals(List.of("sub"), complete(file(), "su"));
    }

    public void testARelativeWorkingDirectoryCompletesFoldersFromTheProjectDirectory() {
        String projectDirectory = getProject().getBasePath();
        assertNotNull(projectDirectory);
        focus(workingDirectory());

        assertEquals(Path.of(projectDirectory).resolve("sub").toAbsolutePath().toString(),
                workingDirectory().getCompletionFinder().normalize("sub"));
        // folders only
        String separator = workingDirectory().getCompletionFinder().getSeparator();
        assertEquals(List.of("sub"), complete(workingDirectory(), directory + separator + "su"));
        assertEquals(List.of(), complete(workingDirectory(), directory + separator + "sub" + separator + "in"));
    }

    public void testAnAbsolutePathCompletesAsItIs() {
        workingDirectory().setText(directory.resolve("sub").toString());
        focus(file());

        String separator = file().getCompletionFinder().getSeparator();
        assertEquals(List.of("sub"), complete(file(), directory + separator + "su"));
    }

    /**
     * Gives the focus to the given field and takes it away again, as when the user clicks into it and then elsewhere.
     * The caret of the field starts blinking when the field gets the focus, with a Swing timer which only losing it
     * stops: the field isn't shown, so nothing else would stop it.
     */
    private static void focus(@NotNull DAPPathField field) {
        var textField = field.getTextField();
        var listeners = textField.getFocusListeners();
        var gained = new FocusEvent(textField, FocusEvent.FOCUS_GAINED);
        for (var listener : listeners) {
            listener.focusGained(gained);
        }
        var lost = new FocusEvent(textField, FocusEvent.FOCUS_LOST);
        for (var listener : listeners) {
            listener.focusLost(lost);
        }
    }

    /**
     * Returns the names which the path completion of the given field suggests for the given text, as IntelliJ's
     * completion popup of the field computes them.
     */
    private static @NotNull List<String> complete(@NotNull DAPPathField field, @NotNull String typed) {
        LocalFsFinder finder = field.getCompletionFinder();
        var filter = new LocalFsFinder.FileChooserFilter(field.getFileChooserDescriptor(), true);
        return FileTextFieldUtil.processCompletion(typed, finder, filter, Map.of(), null).variants.stream()
                .map(FileLookup.LookupFile::getName)
                .sorted()
                .toList();
    }

    private static @NotNull VirtualFile find(@NotNull Path path) {
        VirtualFile file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path);
        assertNotNull("no file " + path, file);
        return file;
    }

    /**
     * Creates a DAP run configuration from the template, as one created from a file or added by the user.
     */
    private @NotNull DAPRunConfiguration create() {
        var factory = ConfigurationTypeUtil.findConfigurationType("DAPConfiguration").getConfigurationFactories()[0];
        return (DAPRunConfiguration) RunManager.getInstance(getProject()).createConfiguration("test", factory).getConfiguration();
    }

    private @NotNull DAPPathField workingDirectory() {
        return field("dap.settings.editor.configuration.cwd.field");
    }

    private @NotNull DAPPathField file() {
        return field("dap.settings.editor.configuration.file.field");
    }

    /**
     * Returns the field of the editor with the label of the given key.
     */
    private @NotNull DAPPathField field(@NotNull String labelKey) {
        String label = DAPBundle.message(labelKey);
        return UIUtil.findComponentsOfType(editor.getComponent(), JLabel.class).stream()
                .filter(candidate -> label.equals(candidate.getText()))
                .map(JLabel::getLabelFor)
                .filter(DAPPathField.class::isInstance)
                .map(DAPPathField.class::cast)
                .findFirst()
                .orElseThrow(() -> new AssertionError("No path field labeled " + label));
    }
}
