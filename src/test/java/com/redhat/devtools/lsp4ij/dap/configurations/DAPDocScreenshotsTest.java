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

import com.intellij.diff.DiffManager;
import com.intellij.diff.tools.util.DiffSplitter;
import com.intellij.execution.RunManager;
import com.intellij.execution.RunnerAndConfigurationSettings;
import com.intellij.execution.impl.ConsoleViewImpl;
import com.intellij.execution.impl.SingleConfigurationConfigurable;
import com.intellij.execution.ui.ConsoleViewContentType;
import com.intellij.icons.AllIcons;
import com.intellij.ide.ui.html.LafCssProviderKt;
import com.intellij.ide.ui.laf.LookAndFeelThemeAdapter;
import com.intellij.ide.ui.laf.LookAndFeelThemeAdapterKt;
import com.intellij.ide.ui.laf.UIThemeLookAndFeelInfoImpl;
import com.intellij.ide.ui.laf.UiThemeProviderListManager;
import com.intellij.notification.Notification;
import com.intellij.notification.Notifications;
import com.intellij.notification.impl.NotificationsManagerImpl;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.AnActionHolder;
import com.intellij.openapi.actionSystem.impl.ActionButton;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl;
import com.intellij.openapi.editor.colors.EditorColorsManager;
import com.intellij.openapi.editor.colors.EditorColorsScheme;
import com.intellij.openapi.editor.colors.impl.EditorColorsSchemeImpl;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.MasterDetailsComponent;
import com.intellij.openapi.ui.Painter;
import com.intellij.openapi.ui.Splitter;
import com.intellij.openapi.ui.popup.JBPopup;
import com.intellij.openapi.ui.popup.ListPopup;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.DummyIcon;
import com.intellij.openapi.util.IconLoader;
import com.intellij.openapi.util.JDOMUtil;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.util.text.TextWithMnemonic;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess;
import com.intellij.openapi.wm.IdeGlassPane;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.ui.BalloonImpl;
import com.intellij.ui.BalloonLayoutConfiguration;
import com.intellij.ui.BalloonLayoutData;
import com.intellij.ui.EditorTextField;
import com.intellij.ui.HyperlinkLabel;
import com.intellij.ui.IconManager;
import com.intellij.ui.components.DropDownLink;
import com.intellij.ui.components.JBTabbedPane;
import com.intellij.ui.components.labels.LinkLabel;
import com.intellij.ui.icons.CoreIconManager;
import com.intellij.util.ui.JBInsets;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;
import com.intellij.util.ui.tree.TreeUtil;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.ServerMessageHandler;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.definitions.DebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptorFactory;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplate;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplateBase;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplateManager;
import com.redhat.devtools.lsp4ij.dap.settings.DebugAdapterServerConfigurable;
import com.redhat.devtools.lsp4ij.dap.settings.DebugAdapterServerListConfigurable;
import com.redhat.devtools.lsp4ij.dap.settings.ui.ChooseDebugServerTemplatePopupUI;
import com.redhat.devtools.lsp4ij.dap.settings.ui.NewDebugAdapterServerDialog;
import com.redhat.devtools.lsp4ij.dap.settings.ui.NewDebugAdapterServerDialogs;
import com.redhat.devtools.lsp4ij.installation.InstallerOutputDialogs;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerOutput.PrintedText;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateBase;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateManager;
import com.redhat.devtools.lsp4ij.launching.ui.ChooseLanguageServerTemplatePopupUI;
import com.redhat.devtools.lsp4ij.launching.ui.NewLanguageServerDialog;
import com.redhat.devtools.lsp4ij.project.ProjectDebugAdapterModel;
import com.redhat.devtools.lsp4ij.project.ProjectDebugAdapters;
import com.redhat.devtools.lsp4ij.project.ProjectLanguageServerModel;
import com.redhat.devtools.lsp4ij.project.ProjectLanguageServers;
import com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport;
import com.redhat.devtools.lsp4ij.project.ProjectServersLoader;
import com.redhat.devtools.lsp4ij.project.ProjectUserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.project.ProjectUserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.ServerMapping;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.settings.LanguageServerListConfigurable;
import com.redhat.devtools.lsp4ij.settings.ServerGroupConfigurable;
import com.redhat.devtools.lsp4ij.settings.ServerTrace;
import com.redhat.devtools.lsp4ij.settings.VSCodeSettings;
import com.redhat.devtools.lsp4ij.settings.ui.CommandLineWidget;
import com.redhat.devtools.lsp4ij.settings.ui.JsonTextField;
import com.redhat.devtools.lsp4ij.settings.ui.ServerMappingsPanel;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import com.redhat.devtools.lsp4ij.ui.FormPanelBuilder;
import kotlin.coroutines.EmptyCoroutineContext;
import kotlinx.coroutines.BuildersKt;
import kotlinx.coroutines.CoroutineScope;
import org.eclipse.lsp4j.MessageParams;
import org.eclipse.lsp4j.MessageType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.imageio.ImageIO;
import javax.swing.AbstractButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JEditorPane;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.JRootPane;
import javax.swing.JScrollBar;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.JTree;
import javax.swing.LookAndFeel;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import javax.swing.UnsupportedLookAndFeelException;
import javax.swing.plaf.FontUIResource;
import javax.swing.text.html.StyleSheet;
import javax.swing.tree.TreeNode;
import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.GraphicsEnvironment;
import java.awt.Graphics2D;
import java.awt.Insets;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.event.MouseListener;
import java.awt.event.MouseMotionListener;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * Renders the screenshots of the DAP documentation which show the editor of a DAP run configuration and the Debug
 * Adapter Protocol settings page, with the debug adapters of the templates of LSP4IJ, so that they can be made again
 * whenever these change (docs/dap/DeveloperGuide.md#screenshots-of-the-documentation), and the screenshots of the user
 * guide of LSP4IJ which show the Language Servers settings page with a language server of a template, and the
 * notification of a window/showMessage.
 * <p>
 * With the environment variable {@value #IMAGES_DIRECTORY_VARIABLE} set to the images directory of the DAP
 * documentation, {@code docs/dap/images}, it renders them as the IDE shows them with the New UI and its Dark theme, at
 * twice their size, with red rounded rectangles around what the text points at, and writes them there. Otherwise it
 * renders them in memory with the look and feel of the tests, and checks that each one renders: something is painted,
 * what a rectangle points at is found, and the DAP parameters have an editor and a text.
 */
public class DAPDocScreenshotsTest extends BasePlatformTestCase {

    private static final String IMAGES_DIRECTORY_VARIABLE = "LSP4IJ_DOC_SCREENSHOTS";

    // As the screenshots of a Mac with a Retina display, which the documentation has
    private static final int SCALE = 2;
    // The width of the page of a run configuration, and of the settings page, as the dialogs of the IDE show them
    private static final int RUN_CONFIGURATION_WIDTH = 760;
    private static final int SETTINGS_WIDTH = 760;
    // The size of a settings page with its list of servers, the part of the Settings dialog at the right of its tree
    private static final int SETTINGS_LIST_WIDTH = 960;
    // Wider for the groups of a project which shares servers, whose list shows that a server of the IDE is replaced
    // in the project, next to the page, which can't be narrower than its tabs (#2588)
    private static final int PROJECT_SETTINGS_LIST_WIDTH = 1080;
    private static final int SETTINGS_LIST_HEIGHT = 580;
    // The size of the form of the New Language Server dialog, as the dialog shows it when it opens, with its Store in row
    private static final int NEW_LANGUAGE_SERVER_WIDTH = 740;
    private static final int NEW_LANGUAGE_SERVER_HEIGHT = 570;
    // The size of the diff viewer of Show differences, as high as the values of a debug adapter
    private static final int DIFFERENCES_WIDTH = 1000;
    private static final int DIFFERENCES_HEIGHT = 400;
    // The home directory of the examples of the documentation
    private static final String HOME = "/home/user";
    // The window of Show Installer Output, as large as its console needs to show all of what the installation printed
    private static final int INSTALLER_OUTPUT_WIDTH = 1080;
    private static final int INSTALLER_OUTPUT_HEIGHT = 850;
    // The rectangles of the screenshots which the documentation has
    private static final Color CALLOUT_COLOR = new Color(0xE0, 0x1B, 0x24);
    private static final float CALLOUT_WIDTH = 2.5f;
    private static final int CALLOUT_GAP = 3;
    private static final int CALLOUT_ARC = 10;
    private static final int MARGIN = 8;

    private static final String PROJECT = HOME + "/project";
    // The message of the window/showMessage of the user guide
    private static final String SHOW_MESSAGE = "Failed to discover workspace.\nConsider adding the `Cargo.toml` of the "
            + "workspace to the [`linkedProjects`](https://rust-analyzer.github.io/manual.html#rust-analyzer.linkedProjects)"
            + " setting.\n\nFailed to load workspaces.";
    // The key of the style sheet of the IDE in the UI defaults, which the HTML editor kits of the IDE add to theirs
    private static final String GLOBAL_STYLE_SHEET = "HTMLEditorKit.jbStyleSheet";

    static {
        // AllIcons keeps the icons which the icon manager gives as it is first used, as the application of the tests
        // starts, and those of the icon manager of the tests paint nothing, as the arrows of the drop-downs: the
        // screenshots need the icons of the IDE, which its icon manager gives once it is activated before
        if (getImagesDirectory() != null) {
            IconManager.Companion.deactivate();
            IconManager.Companion.activate(new CoreIconManager());
            IconLoader.activate();
        }
    }

    // What a screenshot undoes once it is made, the last first: the window, the editor, and the servers
    private final Deque<Runnable> cleanups = new ArrayDeque<>();

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        // The templates are read from the jar of LSP4IJ in the test sandbox, outside the roots that a test may read
        for (String folder : List.of("/templates/dap", "/templates/lsp")) {
            String templates = PathManager.getResourceRoot(DAPTemplateManager.class, folder);
            assertNotNull(templates);
            VfsRootAccess.allowRootAccess(getTestRootDisposable(), templates);
        }
    }

    public void testScreenshots() throws Exception {
        Path imagesDirectory = getImagesDirectory();
        if (imagesDirectory == null) {
            for (Shot shot : shots()) {
                checkRenders(shot);
            }
            return;
        }
        try (var ignored = DocumentationTheme.install()) {
            for (Shot shot : shots()) {
                BufferedImage image = render(shot);
                // A screenshot of the user guide of LSP4IJ is in its images directory, next to the DAP guides
                Path file = imagesDirectory.resolve(shot.path()).normalize();
                Files.createDirectories(file.getParent());
                ImageIO.write(image, "png", file.toFile());
            }
        }
    }

    // The screenshots

    private @NotNull List<Shot> shots() {
        List<Shot> shots = new ArrayList<>();
        // User guide: a run configuration of VSCode JS Debug, and the settings page of its debug adapter
        shots.add(runConfiguration("DAP_run_configuration.png", "Debug JS", "vscode-js-debug")
                .with(c -> c.setFile(PROJECT + "/test.js")));
        // The short form of a run configuration, with the options of Modify options, as the user opens it (#2557)
        shots.add(runConfiguration("DAP_run_configuration_modify_options.png", "Debug JS", "vscode-js-debug")
                .with(c -> c.setWorkingDirectory(""))
                .modifyOptions("File"));
        shots.add(runConfiguration("DAP_run_configuration_new.png", "Unnamed", null)
                .cropBelow(ui -> ui.labelled("Debug adapter:"))
                .callout(ui -> ui.button("New…")));
        shots.add(runConfiguration("DAP_run_configuration_own_parameters.png", "Debug JS", "vscode-js-debug")
                .with(c -> {
                    c.setFile(PROJECT + "/test.js");
                    c.setDapParameters("""
                            {
                              "type": "pwa-node",
                              "name": "Launch JavaScript file",
                              "request": "launch",
                              "program": "${file}",
                              "cwd": "${workspaceFolder}",
                              "args": ["--verbose"]
                            }""");
                })
                // The link which compares, an action link, above the one which resets (#2736), which name the debug
                // configuration and its debug adapter (#2756)
                .callout(ui -> ui.union(ui.button("Compare with 'Launch JavaScript file' of 'VSCode JS Debug'"),
                        ui.link("Reset to 'Launch JavaScript file' of 'VSCode JS Debug'"))));
        Consumer<DAPRunConfiguration> copiedBy030 = c -> {
            // As LSP4IJ 0.30 copied its debug adapter, whose command changed since
            var debugAdapter = (UserDefinedDebugAdapterServerDefinition) c.getOptions().getDebugAdapterServer();
            c.setServerName(debugAdapter.getDisplayName());
            c.setServerUrl(debugAdapter.getUrl());
            c.setCommand("python3.12 -m debugpy.adapter");
            c.setServerMappings(new ArrayList<>(debugAdapter.getFileTypeMappings()));
            c.setFile(PROJECT + "/test.py");
        };
        shots.add(runConfiguration("DAP_run_configuration_own_values.png", "Debug Python", "python-debugpy")
                .shared()
                .with(copiedBy030)
                .callout(ui -> ui.union(ui.textStartingWith("This run configuration has its own"),
                        ui.link("Move them to a debug adapter of the settings"))));
        // What Show differences of that run configuration shows (#2622)
        shots.add(differences("DAP_run_configuration_own_values_differences.png", "Debug Python", "python-debugpy")
                .with(copiedBy030));
        shots.add(debugAdapters("DAP_settings.png", "vscode-js-debug", "Server",
                "go-delve", "julia-debugadapter", "swift-lldb"));
        // A debug adapter which the project shares in .lsp4ij/dap, in the group of the project, over the one of the IDE of
        // its id, which it replaces in this project, and the choice of the New Debug Adapter Server dialog which stores
        // one there (#2588)
        shots.add(debugAdapters("DAP_settings_project.png", "vscode-js-debug", "Server",
                "vscode-js-debug", "go-delve")
                .inProject()
                .callout(ui -> ui.union(ui.label("Stored in"), ui.button(".lsp4ij/dap/VSCode JS Debug"))));
        shots.add(newDebugAdapter("DAP_new_store_in_project.png", "vscode-js-debug")
                .inProject()
                .cropBelow(ui -> ui.label("Name:"))
                .callout(ui -> ui.union(ui.button("This IDE"), ui.textStartingWith("In .lsp4ij/dap/"))));
        shots.add(settings("DAP_settings_server.png", "vscode-js-debug", "Server"));
        shots.add(settings("DAP_settings_mappings.png", "vscode-js-debug", "Mappings").height(420));
        // As high as the JSON editor's text, which takes the rest of the tab, below the fields of both debug modes
        shots.add(settings("DAP_settings_configuration.png", "vscode-js-debug", "Configuration").height(571));
        shots.add(settings("DAP_settings_installer.png", "vscode-js-debug", "Installer").height(560));

        // Developer guide
        shots.add(settings("developer-guide/DAP_generic_interface_server.png", "vscode-js-debug", "Server")
                .callout(Ui::commandLine)
                .callout(Ui::logPattern));
        shots.add(runConfiguration("developer-guide/DAP_test_step1.png", "Debug TypeScript", null)
                .pluginDebugAdapter("typescript", "TypeScript")
                .with(c -> c.setFile(PROJECT + "/test.ts"))
                // Without the DAP parameters, which the descriptor of the plugin gives
                .cropBelow(ui -> ui.labelled("File:"))
                .callout(ui -> ui.labelled("Debug adapter:")));

        // The pages of the templates
        addTemplatePage(shots, "codelldb", "Debug Rust", PROJECT + "/target/debug/project", "file_mappings.png");
        addTemplatePage(shots, "go-delve", "Debug Go", PROJECT + "/test.go", "file_mappings_tab.png");
        addTemplatePage(shots, "julia-debugadapter", "julia", "Debug Julia", PROJECT + "/test.jl",
                "file_mappings.png");
        addTemplatePage(shots, "swift-lldb", "Debug Swift", PROJECT + "/.build/debug/swift-executable",
                "file_mappings_tab.png");
        addTemplatePage(shots, "vscode-js-debug", "Debug JS", PROJECT + "/test.js", "file_mappings_tab.png");
        addTemplatePage(shots, "python-debugpy", "Debug Python", PROJECT + "/test.py", "file_mappings.png");
        addTemplatePage(shots, "ruby-rdbg", "Debug Ruby", PROJECT + "/hello.rb", "file_mappings.png");

        // The attach of Python - Debugpy, whose address and port are $connect.host and $connect.port
        shots.add(runConfiguration("python-debugpy/run_configuration.png", "Debug Python", "python-debugpy")
                .with(c -> {
                    c.setFile(PROJECT + "/test.py");
                    c.setDebugMode(DebugMode.ATTACH);
                })
                .callout(ui -> ui.button("Attach")));
        shots.add(runConfiguration("python-debugpy/attach_fields_preview.png", "Debug Python", "python-debugpy")
                .with(c -> c.setDebugMode(DebugMode.ATTACH))
                .crop(Ui::attachFields)
                .callout(ui -> ui.label("127.0.0.1"))
                .callout(ui -> ui.label("5678")));
        shots.add(runConfiguration("python-debugpy/attach_fields_forced.png", "Debug Python", "python-debugpy")
                .with(c -> {
                    c.setDebugMode(DebugMode.ATTACH);
                    c.setAttachAddress("localhost");
                    c.setAttachPort("5678");
                })
                .crop(Ui::attachFields));

        // The attach of Ruby Debug, whose attach configuration has no port
        shots.add(runConfiguration("ruby-rdbg/run_configuration.png", "Debug Ruby", "ruby-rdbg")
                .with(c -> {
                    c.setFile(PROJECT + "/hello.rb");
                    c.setDebugMode(DebugMode.ATTACH);
                })
                .callout(ui -> ui.button("Attach")));
        shots.add(runConfiguration("ruby-rdbg/attach_fields_preview.png", "Debug Ruby", "ruby-rdbg")
                .with(c -> {
                    c.setFile(PROJECT + "/hello.rb");
                    c.setDebugMode(DebugMode.ATTACH);
                    c.setDapParameters("""
                            {
                              "type": "rdbg",
                              "name": "Attach with rdbg",
                              "request": "attach",
                              "localfs": true,
                              "port": 12345
                            }""");
                })
                .callout(ui -> ui.label("12345")));
        shots.add(runConfiguration("ruby-rdbg/attach_fields_forced.png", "Debug Ruby", "ruby-rdbg")
                .with(c -> {
                    c.setDebugMode(DebugMode.ATTACH);
                    c.setAttachAddress("localhost");
                    c.setAttachPort("12345");
                })
                .crop(Ui::attachFields));

        // The TypeScript file of VSCode JS Debug
        shots.add(runConfiguration("vscode-js-debug/run_configuration_ts.png", "Debug TS", "vscode-js-debug")
                .with(c -> {
                    c.setFile(PROJECT + "/test.ts");
                    c.setDebugConfigurationId(idOf(c, "Launch TypeScript file"));
                })
                .callout(ui -> ui.labelled("Debug configuration:"))
                .callout(ui -> ui.labelled("File:")));

        // Docker: Dockerfile Build Debugging
        shots.add(runConfiguration("buildx-dockerfile/setup-05-file-selection.png", "Debug Dockerfile",
                "buildx-dockerfile")
                .with(c -> c.setFile(PROJECT + "/Dockerfile"))
                .callout(ui -> ui.labelled("File:")));
        shots.add(runConfiguration("buildx-dockerfile/config-01-dap-parameters.png", "Debug Dockerfile",
                "buildx-dockerfile")
                .with(c -> {
                    c.setFile(PROJECT + "/Dockerfile");
                    c.setDapParameters("""
                            {
                              "request": "launch",
                              "dockerfile": "${file}",
                              "contextPath": "${workspaceFolder}",
                              "stopOnEntry": true,
                              "target": "stage2"
                            }""");
                })
                .callout(ui -> ui.json()));

        // The user guide of LSP4IJ, in docs/images: the page with its toolbar, and the Mappings tab of a language server of
        // a template
        shots.add(languageServers("../../images/LanguageServerPreferences.png", "gopls", "Server",
                "rust-analyzer", "typescript-language-server"));
        shots.add(languageServers("../../images/LanguageServerPreferencesMappings.png", "gopls", "Mappings",
                "rust-analyzer", "typescript-language-server"));
        // The Configuration tab, which tells that .vscode/settings.json has settings for the language server (#2920)
        shots.add(languageServers("../../images/LanguageServerVSCodeSettings.png", "gopls", "Configuration",
                "rust-analyzer", "typescript-language-server")
                .vsCodeSettings("{\"gopls\": {\"ui.semanticTokens\": true}}")
                .callout(ui -> ui.union(
                        ui.button(".vscode/settings.json"),
                        ui.label(LanguageServerBundle.message("language.server.vscode.settings.hint.used.over")),
                        ui.button(LanguageServerBundle.message("language.server.vscode.settings.hint.turn.off")))));
        // The Debug tab, its Error reporting, which the README points at, and the + of the toolbar, which creates a
        // language server (#2797)
        shots.add(languageServers("../../images/LanguageServerPreferencesDebug.png", "gopls", "Debug",
                "rust-analyzer", "typescript-language-server"));
        shots.add(languageServers("../../images/troubleshooting/LanguageServerErrorReportingSetting.png", "gopls",
                "Debug", "rust-analyzer", "typescript-language-server")
                .callout(ui -> ui.union(ui.label("Error reporting:"), ui.next(ui.label("Error reporting:")))));
        shots.add(languageServers("../../images/user-defined-ls/NewLanguageServerFromSettings.png", "gopls", "Server",
                "rust-analyzer", "typescript-language-server")
                .callout(ui -> ui.action(LanguageServerBundle.message("action.lsp.console.new.language.server.text"))));
        // The pages of the templates whose command is the program on the PATH until their installer gives them the one
        // it downloads (#2700)
        shots.add(newLanguageServer("../../images/user-defined-ls/rust-analyzer/select_template.png", "rust-analyzer"));
        shots.add(newLanguageServer("../../images/user-defined-ls/ada-language-server/new_language_server_dialog.png",
                "ada_language_server"));
        shots.add(newLanguageServer("../../images/user-defined-ls/wgsl-analyzer/new_language_server_dialog.png",
                "wgsl-analyzer"));
        // The pages of the other templates which show the New Language Server dialog with their template chosen (#2797)
        for (String template : List.of("clojure-lsp", "erlang-ls", "gopls", "julia", "metals", "sourcekit-lsp",
                "typescript-language-server", "vscode-css-language-server")) {
            shots.add(newLanguageServer("../../images/user-defined-ls/" + template + "/select_template.png", template));
        }
        for (String template : List.of("astro-ls", "eo-lsp-server", "jq-lsp", "perl-lsp", "stylelint-lsp", "terraform-ls",
                "vscode-eslint-language-server")) {
            shots.add(newLanguageServer("../../images/user-defined-ls/" + template + "/new_language_server_dialog.png",
                    template));
        }
        // The New Language Server dialog as it opens, with the popup of Choose template..., with the template of the
        // page selected, and without a template, as the user guide shows it (#2797)
        String chooseTemplate = LanguageServerBundle.message("new.language.server.dialog.choose.template");
        for (String template : List.of("clangd", "ruby-lsp", "svelte-language-server")) {
            shots.add(newLanguageServer("../../images/user-defined-ls/" + template + "/select_template.png", template)
                    .chooseTemplate()
                    .callout(ui -> ui.link(chooseTemplate)));
        }
        shots.add(newLanguageServer("../../images/user-defined-ls/harper-ls/new_language_server_dialog.png", "harper-ls")
                .chooseTemplate()
                .callout(ui -> ui.link(chooseTemplate)));
        shots.add(newLanguageServer("../../images/user-defined-ls/NewLanguageServerWithDefaultTemplate.png",
                "ada_language_server")
                .chooseTemplate()
                .callout(ui -> ui.link(chooseTemplate)));
        shots.add(newLanguageServer("../../images/user-defined-ls/NewLanguageServerDialogEmpty.png"));
        shots.add(newLanguageServer("../../images/user-defined-ls/NewLanguageServerWithCustomTemplate.png")
                .callout(ui -> ui.link(LanguageServerBundle.message("new.language.server.dialog.import.template"))));
        // A language server which the project shares in .lsp4ij/lsp, in the group of the project, over the one of the IDE
        // of its id, which it replaces in this project, and the choice of the New Language Server dialog which stores
        // one there (#2588)
        shots.add(languageServers("../../images/user-defined-ls/LanguageServersOfTheProject.png", "gopls", "Server",
                "gopls", "rust-analyzer")
                .inProject()
                .callout(ui -> ui.union(ui.label("Stored in"), ui.button(".lsp4ij/lsp/Go Language Server"))));
        shots.add(newLanguageServer("../../images/user-defined-ls/StoreInProject.png", "gopls")
                .inProject()
                .cropBelow(ui -> ui.label("Name:"))
                .callout(ui -> ui.union(ui.button("This IDE"), ui.textStartingWith("In .lsp4ij/lsp/"))));
        // The notification of a window/showMessage, with the action of the link of its message under it (#2655)
        shots.add(notification("../../images/lsp-support/window_showMessage.png"));
        // The window of Show Installer Output, with what a Reinstall of a language server printed (#2772)
        shots.add(installerOutput("../../images/user-defined-ls/InstallerOutput.png"));
        return shots;
    }

    private void addTemplatePage(@NotNull List<Shot> shots, @NotNull String template, @NotNull String name,
                                 @NotNull String file, @NotNull String mappings) {
        addTemplatePage(shots, template, template, name, file, mappings);
    }

    /**
     * Adds the screenshots of the page of a template: the run configuration which uses its debug adapter, its trace,
     * and the Server and Mappings tabs of its debug adapter in the settings, with its command, and its log pattern when
     * the client waits for one.
     */
    private void addTemplatePage(@NotNull List<Shot> shots, @NotNull String template, @NotNull String page,
                                 @NotNull String name, @NotNull String file, @NotNull String mappings) {
        shots.add(runConfiguration(page + "/select_new_server.png", name, template)
                .callout(ui -> ui.labelled("Debug adapter:")));
        // The New Debug Adapter Server dialog as it opens, with the popup of Choose template... (#2797)
        shots.add(newDebugAdapter(page + "/select_template.png", template)
                .chooseTemplate()
                .cropBelow(ui -> ui.label("Name:"))
                .callout(ui -> ui.link(DAPBundle.message("new.debug.adapter.dialog.choose.template"))));
        if (!page.equals("python-debugpy") && !page.equals("ruby-rdbg")) {
            // Python and Ruby show an attach
            shots.add(runConfiguration(page + "/run_configuration.png", name, template)
                    .with(c -> c.setFile(file))
                    .callout(ui -> ui.labelled("File:")));
        }
        shots.add(runConfiguration(page + "/set_traces.png", name, template)
                .with(c -> {
                    c.setFile(file);
                    c.setServerTrace(ServerTrace.verbose);
                })
                .callout(ui -> ui.union(ui.label("Trace:"), ui.labelled("Trace:"))));
        Shot server = settings(page + "/server_tab.png", template, "Server").callout(Ui::commandLine);
        DAPTemplate dapTemplate = DAPTemplateManager.getInstance().findTemplateById(template);
        assertNotNull("The " + template + " template is bundled", dapTemplate);
        if (dapTemplate.getDebugServerReadyPattern() != null && !dapTemplate.getDebugServerReadyPattern().isBlank()) {
            server.callout(Ui::logPattern);
        }
        shots.add(server);
        shots.add(settings(page + "/" + mappings, template, "Mappings").height(420));
    }

    /**
     * Returns a screenshot of a run configuration of the given name, which uses the debug adapter of the given template.
     */
    private static @NotNull Shot runConfiguration(@NotNull String path, @NotNull String name,
                                                  @Nullable String template) {
        return new Shot(path, Kind.RUN_CONFIGURATION, template, name, null);
    }

    /**
     * Returns a screenshot of what Show differences shows of a run configuration of the given name, which uses the
     * debug adapter of the given template.
     */
    private static @NotNull Shot differences(@NotNull String path, @NotNull String name, @NotNull String template) {
        return new Shot(path, Kind.DIFFERENCES, template, name, null);
    }

    /**
     * Returns a screenshot of the given tab of the settings page of the debug adapter of the given template.
     */
    private static @NotNull Shot settings(@NotNull String path, @NotNull String template, @NotNull String tab) {
        return new Shot(path, Kind.SETTINGS, template, null, tab);
    }

    /**
     * Returns a screenshot of the Debug Adapter Protocol settings page, with the list of the debug adapters of the given
     * templates, which shows the given tab of the page of the debug adapter of the first one.
     */
    private static @NotNull Shot debugAdapters(@NotNull String path, @NotNull String template, @NotNull String tab,
                                               @NotNull String... others) {
        return new Shot(path, Kind.DEBUG_ADAPTERS, template, null, tab).others(others);
    }

    /**
     * Returns a screenshot of the Language Servers settings page, with the list of the language servers of the given
     * templates, which shows the given tab of the page of the language server of the first one.
     */
    private static @NotNull Shot languageServers(@NotNull String path, @NotNull String template, @NotNull String tab,
                                                 @NotNull String... others) {
        return new Shot(path, Kind.LANGUAGE_SERVERS, template, null, tab).others(others);
    }

    /**
     * Returns a screenshot of the Server tab of the New Language Server dialog, with the given template chosen.
     */
    private static @NotNull Shot newLanguageServer(@NotNull String path, @NotNull String template) {
        return new Shot(path, Kind.NEW_LANGUAGE_SERVER, template, null, "Server");
    }

    /**
     * Returns a screenshot of the Server tab of the New Language Server dialog, as it opens, without a template.
     */
    private static @NotNull Shot newLanguageServer(@NotNull String path) {
        return new Shot(path, Kind.NEW_LANGUAGE_SERVER, null, null, "Server");
    }

    /**
     * Returns a screenshot of the Server tab of the New Debug Adapter Server dialog, with the given template chosen.
     */
    private static @NotNull Shot newDebugAdapter(@NotNull String path, @NotNull String template) {
        return new Shot(path, Kind.NEW_DEBUG_ADAPTER, template, null, "Server");
    }

    /**
     * Returns a screenshot of the balloon of the notification of the window/showMessage of the user guide, the error of
     * Rust Analyzer whose message has a link.
     */
    private static @NotNull Shot notification(@NotNull String path) {
        return new Shot(path, Kind.NOTIFICATION, null, null, null);
    }

    /**
     * Returns a screenshot of the window of Show Installer Output, with what a Reinstall of the TypeScript language
     * server printed.
     */
    private static @NotNull Shot installerOutput(@NotNull String path) {
        return new Shot(path, Kind.INSTALLER_OUTPUT, null, null, null);
    }

    // Rendering

    /**
     * What a screenshot shows: the editor of a run configuration, the page of a debug adapter in the settings, or the
     * Debug Adapter Protocol or Language Servers settings page, with its list of servers, as the Settings dialog shows
     * it at the right of its tree, or the New Language Server or New Debug Adapter Server dialog with a template, or the
     * balloon of a notification.
     */
    private enum Kind {
        RUN_CONFIGURATION, DIFFERENCES, SETTINGS, DEBUG_ADAPTERS, LANGUAGE_SERVERS, NEW_LANGUAGE_SERVER, NEW_DEBUG_ADAPTER,
        NOTIFICATION, INSTALLER_OUTPUT
    }

    /**
     * A screenshot: the run configuration or the settings page which it shows, what it crops, and what its rectangles
     * point at, which the screenshots set up as they are listed.
     */
    private static final class Shot {

        private final @NotNull String path;
        private final @NotNull Kind kind;
        // The template of the debug adapter, or null for none
        private final @Nullable String template;
        // The name of the run configuration
        private final @Nullable String name;
        // The tab of the settings page
        private final @Nullable String tab;
        // The templates of the other servers of the list of a settings page
        private List<String> others = List.of();
        private final List<Function<Ui, Rectangle>> callouts = new ArrayList<>();
        // The height of the settings page, for a tab whose content fills it, and otherwise none
        private int height = -1;
        private boolean shared;
        // The server of a settings list is one of the project, which it shares in .lsp4ij, and the New dialog stores
        // the server in the project (#2588)
        private boolean inProject;
        private @Nullable String pluginId;
        private @Nullable String pluginName;
        private @NotNull Consumer<DAPRunConfiguration> setup = c -> {};
        private @Nullable Function<Ui, Rectangle> crop;
        private @Nullable Function<Ui, Rectangle> cropBelow;
        // The option of Modify options which is selected in its popup, which the screenshot shows open, or null
        private @Nullable String modifyOptions;
        // The New dialog shows the popup of Choose template... open, with the template of the shot selected, rather
        // than the template chosen
        private boolean chooseTemplate;
        // The .vscode/settings.json of the project, or null for none
        private @Nullable String vsCodeSettings;

        private Shot(@NotNull String path, @NotNull Kind kind, @Nullable String template, @Nullable String name,
                     @Nullable String tab) {
            this.path = path;
            this.kind = kind;
            this.template = template;
            this.name = name;
            this.tab = tab;
        }

        @NotNull String path() {
            return path;
        }

        Shot with(@NotNull Consumer<DAPRunConfiguration> setup) {
            this.setup = this.setup.andThen(setup);
            return this;
        }

        Shot shared() {
            this.shared = true;
            return this;
        }

        Shot inProject() {
            this.inProject = true;
            return this;
        }

        Shot others(@NotNull String... templates) {
            this.others = List.of(templates);
            return this;
        }

        Shot vsCodeSettings(@NotNull String content) {
            this.vsCodeSettings = content;
            return this;
        }

        Shot pluginDebugAdapter(@NotNull String id, @NotNull String name) {
            this.pluginId = id;
            this.pluginName = name;
            return this;
        }

        Shot height(int height) {
            this.height = height;
            return this;
        }

        Shot callout(@NotNull Function<Ui, Rectangle> callout) {
            callouts.add(callout);
            return this;
        }

        /**
         * Crops the screenshot to the given part, with a margin.
         */
        Shot crop(@NotNull Function<Ui, Rectangle> crop) {
            this.crop = crop;
            return this;
        }

        /**
         * Crops the screenshot below the given part.
         */
        Shot cropBelow(@NotNull Function<Ui, Rectangle> cropBelow) {
            this.cropBelow = cropBelow;
            return this;
        }

        /**
         * Shows the popup of Modify options open below its link, with the given option selected, whose hint the popup
         * shows at its bottom.
         */
        Shot modifyOptions(@NotNull String selected) {
            this.modifyOptions = selected;
            return this;
        }

        /**
         * Shows the New dialog as it opens, with the popup of Choose template... open at the right of its link, and the
         * template of the shot selected in it, as before a click on it.
         */
        Shot chooseTemplate() {
            this.chooseTemplate = true;
            return this;
        }
    }

    /**
     * What is rendered: the component, laid out, the part of it which the screenshot shows, and the rectangles.
     */
    private record Picture(@NotNull JComponent root, @NotNull Rectangle crop, @NotNull List<Rectangle> callouts,
                           @NotNull Ui ui, @Nullable Popup popup) {

        private Picture(@NotNull JComponent root, @NotNull Rectangle crop, @NotNull List<Rectangle> callouts,
                        @NotNull Ui ui) {
            this(root, crop, callouts, ui, null);
        }
    }

    /**
     * A popup which the screenshot shows over the component, as its window is: its content, laid out, at the given
     * bounds in the component.
     */
    private record Popup(@NotNull JComponent content, @NotNull Rectangle bounds) {
    }

    private @NotNull BufferedImage render(@NotNull Shot shot) throws Exception {
        try {
            return paint(picture(shot));
        } finally {
            cleanUp();
        }
    }

    private @NotNull Picture picture(@NotNull Shot shot) throws Exception {
        return switch (shot.kind) {
            case RUN_CONFIGURATION -> showRunConfiguration(shot);
            case DIFFERENCES -> showDifferences(shot);
            case SETTINGS -> showSettings(shot);
            case DEBUG_ADAPTERS, LANGUAGE_SERVERS -> showSettingsList(shot);
            case NEW_LANGUAGE_SERVER, NEW_DEBUG_ADAPTER -> showNewServer(shot);
            case NOTIFICATION -> showNotification();
            case INSTALLER_OUTPUT -> showInstallerOutput();
        };
    }

    private void checkRenders(@NotNull Shot shot) throws Exception {
        try {
            Picture picture = picture(shot);
            BufferedImage image = paint(picture);
            assertTrue(shot.path() + ": painted", countColors(image) > 8);
            // The DAP parameters, which the editor of a run configuration shows only while it has its own (#2557)
            var json = shot.kind == Kind.RUN_CONFIGURATION
                    ? picture.ui().findShown(JsonTextField.class)
                    : Optional.<JsonTextField>empty();
            if (json.isPresent()) {
                EditorTextField editor = new Ui(json.get()).find(EditorTextField.class, field -> true);
                // Without a peer, an editor text field has no editor, and paints nothing
                assertNotNull(shot.path() + ": the DAP parameters have an editor", editor.getEditor());
                assertFalse(shot.path() + ": the DAP parameters have a text", json.get().getText().isBlank());
            }
        } finally {
            cleanUp();
        }
    }

    private static int countColors(@NotNull BufferedImage image) {
        return (int) IntStream.range(0, image.getWidth() * image.getHeight())
                .map(i -> image.getRGB(i % image.getWidth(), i / image.getWidth()))
                .distinct()
                .limit(100)
                .count();
    }

    private @NotNull Picture showRunConfiguration(@NotNull Shot shot) throws Exception {
        DebugAdapterServerDefinition debugAdapter = shot.template != null ? createDebugAdapter(shot.template)
                : shot.pluginId != null ? createPluginDebugAdapter(shot.pluginId, Objects.requireNonNull(shot.pluginName))
                : null;
        var factory = DAPConfigurationType.getInstance().getConfigurationFactories()[0];
        var runManager = RunManager.getInstance(getProject());
        RunnerAndConfigurationSettings settings = runManager.createConfiguration(Objects.requireNonNull(shot.name),
                factory);
        var configuration = (DAPRunConfiguration) settings.getConfiguration();
        if (debugAdapter != null) {
            // As choosing it in the editor, or creating a run configuration from a file, does
            configuration.setServerId(debugAdapter.getId());
            configuration.setAttachStartServer(debugAdapter instanceof UserDefinedDebugAdapterServerDefinition userDefined
                    && userDefined.isAttachStartServer());
            // ${workspaceFolder} is the working directory, rather than the directory of the project of the tests
            configuration.setWorkingDirectory(PROJECT);
        }
        shot.setup.accept(configuration);
        if (debugAdapter != null && configuration.getDebugConfigurationId().isEmpty()) {
            // The first debug configuration of the debug mode which the screenshot shows, as choosing the debug adapter
            // refers to it, the one of its debug mode only (#2559)
            configuration.setDebugConfigurationId(firstId(debugAdapter, configuration.getDebugMode()));
        }
        if (shot.shared) {
            // Stored in a shared file, as a run configuration of 0.30 which the migration leaves as it is
            settings.storeInDotIdeaFolder();
            runManager.addConfiguration(settings);
            cleanups.push(() -> runManager.removeConfiguration(settings));
        }
        var configurable = SingleConfigurationConfigurable.editSettings(settings, null);
        JComponent component = configurable.createComponent();
        assertNotNull(component);
        configurable.reset();
        cleanups.push(configurable::disposeUIResources);
        JPanel root = show(component, RUN_CONFIGURATION_WIDTH, -1);
        Ui ui = new Ui(root);
        // Down to the last option which the editor shows, without the empty page below it
        Rectangle crop = new Rectangle(0, 0, root.getWidth(), ui.formBottom() + MARGIN);
        if (shot.crop != null) {
            Rectangle part = shot.crop.apply(ui);
            // With room for the rectangles around what it shows
            part.grow(2 * MARGIN, MARGIN);
            crop = part.intersection(new Rectangle(0, 0, root.getWidth(), root.getHeight()));
        } else if (shot.cropBelow != null) {
            Rectangle part = shot.cropBelow.apply(ui);
            crop.height = part.y + part.height + MARGIN;
        }
        Popup popup = null;
        if (shot.modifyOptions != null) {
            popup = showModifyOptions(ui, shot.modifyOptions);
            // With the popup, which may reach below the editor, as its window does
            Rectangle bounds = new Rectangle(popup.bounds());
            bounds.grow(MARGIN, MARGIN);
            crop = crop.union(bounds);
        }
        return new Picture(root, crop, shot.callouts.stream().map(callout -> callout.apply(ui)).toList(), ui, popup);
    }

    /**
     * Opens the popup of Modify options of the editor of a run configuration, as a click on its link does, with the
     * given option selected, and lays it out below the link, as the popup shows, rather than in a window of its own,
     * which a test can't show.
     */
    private @NotNull Popup showModifyOptions(@NotNull Ui ui, @NotNull String selected) {
        DropDownLink<?> link = ui.find(DropDownLink.class, Ui::isShown);
        assertEquals("Modify options", TextWithMnemonic.parse(link.getText()).getText());
        ListPopup popup = DAPFragmentedEditorFixture.createModifyOptionsPopup(ui.root());
        cleanups.push(() -> Disposer.dispose(popup));
        JComponent content = popup.getContent();
        JList<?> list = UIUtil.findComponentOfType(content, JList.class);
        assertNotNull("The popup of Modify options has a list", list);
        int index = IntStream.range(0, list.getModel().getSize())
                .filter(i -> list.getModel().getElementAt(i) instanceof AnActionHolder holder
                        && selected.equals(holder.getAction().getTemplateText()))
                .findFirst()
                .orElseThrow(() -> new AssertionError(selected + " is in Modify options"));
        // Which shows the hint of the option at the bottom of the popup
        list.setSelectedIndex(index);
        JPanel window = layOutPopup(content);
        // Below the link, as the link shows it, and left of the edge of the editor, as the IDE keeps it on the screen
        Rectangle linkBounds = ui.bounds(link);
        Rectangle bounds = new Rectangle(linkBounds.x, linkBounds.y + linkBounds.height + JBUI.scale(4),
                window.getWidth(), window.getHeight());
        bounds.x = Math.max(MARGIN, Math.min(bounds.x, ui.root().getWidth() - MARGIN - bounds.width));
        return new Popup(window, bounds);
    }

    /**
     * Lays out the given content of a popup in a parent with a peer, as its window, so that it is laid out and painted
     * as it shows, and returns that parent.
     */
    private @NotNull JPanel layOutPopup(@NotNull JComponent content) {
        JPanel window = new JPanel(new BorderLayout());
        window.add(content, BorderLayout.CENTER);
        window.addNotify();
        cleanups.push(window::removeNotify);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        window.setSize(content.getPreferredSize());
        layOut(window);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        layOut(window);
        return window;
    }

    /**
     * Opens the popup of Choose template... of the given New dialog, as a click on its link does, with the template of
     * the given id selected, and lays it out at the right of the link, where the popup shows, rather than in a window of
     * its own, which a test can't show.
     */
    private @NotNull Popup showChooseTemplate(@NotNull Ui ui, @NotNull String templateId, boolean debugAdapter) {
        JBPopup popup = debugAdapter
                ? new ChooseDebugServerTemplatePopupUI(template -> {}).createPopup()
                : new ChooseLanguageServerTemplatePopupUI(template -> {}).createPopup();
        cleanups.push(() -> Disposer.dispose(popup));
        JComponent content = popup.getContent();
        JList<?> list = UIUtil.findComponentOfType(content, JList.class);
        assertNotNull("The popup of Choose template... has a list", list);
        int index = IntStream.range(0, list.getModel().getSize())
                .filter(i -> templateId.equals(list.getModel().getElementAt(i) instanceof DAPTemplate template
                        ? template.getId()
                        : ((LanguageServerTemplate) list.getModel().getElementAt(i)).getId()))
                .findFirst()
                .orElseThrow(() -> new AssertionError(templateId + " is in Choose template..."));
        list.setSelectedIndex(index);
        JPanel window = layOutPopup(content);
        list.ensureIndexIsVisible(index);
        // At the right of the link, at its top, as ChooseItemPopupUI shows it, also if it reaches past the edge of the
        // dialog, as its window does on the screen, rather than over the link
        Rectangle linkBounds = ui.link(debugAdapter
                ? DAPBundle.message("new.debug.adapter.dialog.choose.template")
                : LanguageServerBundle.message("new.language.server.dialog.choose.template"));
        return new Popup(window, new Rectangle(linkBounds.x + linkBounds.width, linkBounds.y, window.getWidth(),
                window.getHeight()));
    }

    /**
     * Shows what Show differences of the hint of a run configuration shows in the diff viewer, in its panel rather than
     * in its dialog.
     */
    private @NotNull Picture showDifferences(@NotNull Shot shot) {
        var debugAdapter = createDebugAdapter(Objects.requireNonNull(shot.template));
        var factory = DAPConfigurationType.getInstance().getConfigurationFactories()[0];
        var configuration = (DAPRunConfiguration) RunManager.getInstance(getProject())
                .createConfiguration(Objects.requireNonNull(shot.name), factory)
                .getConfiguration();
        configuration.setServerId(debugAdapter.getId());
        configuration.setWorkingDirectory(PROJECT);
        shot.setup.accept(configuration);
        var comparison = DAPOwnValuesComparison.compare(configuration, shot.name, debugAdapter, true);
        Disposable disposable = Disposer.newDisposable();
        cleanups.push(() -> Disposer.dispose(disposable));
        var panel = DiffManager.getInstance().createRequestPanel(getProject(), disposable, null);
        panel.setRequest(DAPOwnValuesComparison.createRequest(getProject(), comparison));
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        // Without the curves between the changes of both sides, which the divider paints at the place of the editors
        // on the screen, which a component of the tests, without a window, has none of
        UIUtil.findComponentsOfType(panel.getComponent(), DiffSplitter.class)
                .forEach(splitter -> splitter.setPainter((g, divider) -> {}));
        JPanel root = show(panel.getComponent(), DIFFERENCES_WIDTH, DIFFERENCES_HEIGHT);
        return new Picture(root, new Rectangle(0, 0, root.getWidth(), root.getHeight()), List.of(), new Ui(root));
    }

    private @NotNull Picture showSettings(@NotNull Shot shot) throws Exception {
        DebugAdapterServerDefinition debugAdapter = createDebugAdapter(Objects.requireNonNull(shot.template));
        // The page of the debug adapter, at the right of the list of Settings | Build, Execution, Deployment |
        // Debugger | Debug Adapter Protocol
        var configurable = new DebugAdapterServerConfigurable(debugAdapter, () -> {}, getProject());
        cleanups.push(configurable::disposeUIResources);
        JComponent component = configurable.createComponent();
        assertNotNull(component);
        configurable.reset();
        JPanel root = show(component, SETTINGS_WIDTH, shot.height > 0 ? shot.height : 1000);
        Ui ui = new Ui(root);
        JBTabbedPane tabs = selectTab(ui, Objects.requireNonNull(shot.tab), true);
        var crop = new Rectangle(0, 0, root.getWidth(), root.getHeight());
        if (shot.height <= 0) {
            // Down to the last field of the tab, rather than down to the height of the highest tab
            crop.height = ui.contentBottom(Objects.requireNonNull((JComponent) tabs.getSelectedComponent())) + MARGIN;
        }
        return new Picture(root, crop, shot.callouts.stream().map(callout -> callout.apply(ui)).toList(), ui);
    }

    /**
     * Shows the Debug Adapter Protocol or the Language Servers settings page, with the servers of the templates of the
     * screenshot in its list, and the page of the first one, created from its template, so that it has Compare with
     * template (#2604).
     */
    private @NotNull Picture showSettingsList(@NotNull Shot shot) {
        String template = Objects.requireNonNull(shot.template);
        MasterDetailsComponent configurable;
        if (shot.kind == Kind.DEBUG_ADAPTERS) {
            String selected = (shot.inProject ? createProjectDebugAdapter(template) : createDebugAdapter(template))
                    .getId();
            shot.others.forEach(this::createDebugAdapter);
            var debugAdapters = new DebugAdapterServerListConfigurable(getProject());
            debugAdapters.setDisplayNodeId(selected);
            configurable = debugAdapters;
        } else {
            var server = shot.inProject ? createProjectLanguageServer(template) : createLanguageServer(template);
            String selected = server.getDisplayName();
            if (shot.vsCodeSettings != null) {
                writeVSCodeSettings(shot.vsCodeSettings);
                var vsCodeSettings = VSCodeSettings.getInstance(getProject());
                vsCodeSettings.readLater();
                // Before the page shows, whose hint is then there from the start
                PlatformTestUtil.waitWithEventsDispatching("the file must be read",
                        () -> vsCodeSettings.getUse(server) == VSCodeSettings.Use.USED, 30);
            }
            shot.others.forEach(this::createLanguageServer);
            var languageServers = new LanguageServerListConfigurable(getProject());
            languageServers.setDisplayNodeName(selected);
            configurable = languageServers;
        }
        cleanups.push(configurable::disposeUIResources);
        JComponent component = configurable.createComponent();
        configurable.reset();
        // The list selects the server once the events which its reset queued run, also those which a pending write
        // action holds back on 2025.3+, which one dispatch of the queue doesn't wait for, as on 2026.1 and 2026.2 for
        // a list of a project: it would be shown with its first node, the group of the project, selected, whose page
        // stays, as the list shows the page of a later selection only once the delay of its auto-scroll passes
        ProjectServerTestSupport.dispatchTheEventsQueuedSoFar();
        if (shot.inProject) {
            // Also where no screenshot is written, as on CI: the list groups the servers, and tells that the server of
            // the project replaces the one of the IDE of its id
            JTree tree = Objects.requireNonNull(UIUtil.findComponentOfType(component, JTree.class));
            var nodes = TreeUtil.treeNodeTraverser((TreeNode) tree.getModel().getRoot())
                    .filter(MasterDetailsComponent.MyNode.class).toList();
            assertTrue("the list groups the servers of the project",
                    nodes.stream().anyMatch(node -> ServerGroupConfigurable.isGroup(node,
                            ServerGroupConfigurable.Group.PROJECT)));
            assertTrue("the list tells that the server of the IDE is replaced", nodes.stream().anyMatch(node ->
                    LanguageServerBundle.message("language.servers.group.ide.shadowed").equals(node.getLocationString())));
        }
        JPanel root = show(component, shot.inProject ? PROJECT_SETTINGS_LIST_WIDTH : SETTINGS_LIST_WIDTH,
                SETTINGS_LIST_HEIGHT);
        Ui ui = new Ui(root);
        // The list as wide as the names of its servers, as the user can make it, with the hint of a server of the IDE
        // which one of the project replaces (#2588)
        Splitter splitter = configurable.getSplitter();
        // The IDE keeps the proportion for the next lists, which start from it: as this one found it, rather than as
        // wide as a list of a project needs (#2588)
        float proportion = splitter.getProportion();
        cleanups.push(() -> splitter.setProportion(proportion));
        int listWidth = Math.max(splitter.getFirstComponent().getPreferredSize().width, widthOfRows(root)) + MARGIN;
        splitter.setProportion(Math.max(splitter.getProportion(), (float) listWidth / splitter.getWidth()));
        selectTab(ui, Objects.requireNonNull(shot.tab), shot.kind == Kind.DEBUG_ADAPTERS);
        // The page sets the preview of its command once it is shown
        hideLocalDirectories(root);
        // The page of the server of the template is shown
        ui.button("Compare with template");
        var crop = new Rectangle(0, 0, root.getWidth(), root.getHeight());
        return new Picture(root, crop, shot.callouts.stream().map(callout -> callout.apply(ui)).toList(), ui);
    }

    /**
     * Writes the {@code .vscode/settings.json} of the project, until the screenshot is made.
     */
    private void writeVSCodeSettings(@NotNull String content) {
        try {
            WriteAction.runAndWait(() -> {
                VirtualFile folder = VfsUtil.createDirectoryIfMissing(getProject().getBasePath() + "/.vscode");
                VfsUtil.saveText(folder.findOrCreateChildData(this, "settings.json"), content);
                cleanups.push(() -> {
                    try {
                        WriteAction.runAndWait(() -> folder.delete(this));
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                    NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
                });
            });
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Returns the width which the rows of the tree of the given settings list need, as their renderer paints them, from
     * the left of the list, if a node has a location, as the hint of a server of the IDE which one of the project
     * replaces, which the tree doesn't count in its width; 0 otherwise.
     */
    private static int widthOfRows(@NotNull JComponent root) {
        JTree tree = UIUtil.findComponentOfType(root, JTree.class);
        if (tree == null) {
            return 0;
        }
        PlatformTestUtil.expandAll(tree);
        int width = 0;
        boolean located = false;
        for (int row = 0; row < tree.getRowCount(); row++) {
            var path = tree.getPathForRow(row);
            var bounds = tree.getRowBounds(row);
            if (path == null || bounds == null) {
                continue;
            }
            Object node = path.getLastPathComponent();
            var rendered = tree.getCellRenderer().getTreeCellRendererComponent(tree, node, false, true,
                    tree.getModel().isLeaf(node), row, false);
            located |= node instanceof MasterDetailsComponent.MyNode myNode && myNode.getLocationString() != null;
            int x = SwingUtilities.convertPoint(tree, bounds.x, 0, root).x;
            width = Math.max(width, x + rendered.getPreferredSize().width);
        }
        return located ? width : 0;
    }

    /**
     * Shows the form of the New Language Server or the New Debug Adapter Server dialog, as it opens with the template
     * of the shot chosen, without its window and its buttons.
     */
    private @NotNull Picture showNewServer(@NotNull Shot shot) {
        String templateId = shot.template;
        boolean debugAdapter = shot.kind == Kind.NEW_DEBUG_ADAPTER;
        // As the dialog opens, without a template, when the popup of Choose template... shows the template
        boolean loadTemplate = templateId != null && !shot.chooseTemplate;
        DialogWrapper dialog;
        if (debugAdapter) {
            var newDebugAdapter = new NewDebugAdapterServerDialog(getProject());
            if (loadTemplate) {
                DAPTemplate template = DAPTemplateManager.getInstance().findTemplateById(templateId);
                assertNotNull("The " + templateId + " template is bundled", template);
                NewDebugAdapterServerDialogs.loadFromTemplate(newDebugAdapter, template);
            }
            dialog = newDebugAdapter;
        } else {
            var newLanguageServer = new NewLanguageServerDialog(getProject());
            if (loadTemplate) {
                LanguageServerTemplate template = LanguageServerTemplateManager.getInstance().findTemplateById(templateId);
                assertNotNull("The " + templateId + " template is bundled", template);
                newLanguageServer.loadFromTemplate(template);
            }
            dialog = newLanguageServer;
        }
        cleanups.push(() -> dialog.close(DialogWrapper.CANCEL_EXIT_CODE));
        // Without a window, the form is the topmost parent of the server name field
        Component form = dialog.getPreferredFocusedComponent();
        assertNotNull(shot.path() + ": the server name field", form);
        while (form.getParent() != null) {
            form = form.getParent();
        }
        if (shot.inProject) {
            var thisProject = UIUtil.uiTraverser(form).filter(JRadioButton.class)
                    .filter(button -> "This project".equals(button.getText()))
                    .first();
            assertNotNull("the This project choice", thisProject);
            thisProject.doClick();
        }
        JPanel root = show((JComponent) form, NEW_LANGUAGE_SERVER_WIDTH, NEW_LANGUAGE_SERVER_HEIGHT);
        Ui ui = new Ui(root);
        selectTab(ui, Objects.requireNonNull(shot.tab), debugAdapter);
        hideLocalDirectories(root);
        var crop = new Rectangle(0, 0, root.getWidth(), root.getHeight());
        if (shot.cropBelow != null) {
            Rectangle part = shot.cropBelow.apply(ui);
            crop.height = part.y + part.height + MARGIN;
        }
        Popup popup = null;
        if (shot.chooseTemplate) {
            popup = showChooseTemplate(ui, Objects.requireNonNull(templateId), debugAdapter);
            // With the popup, which may reach below the crop, or past the right edge of the dialog, as its window does
            Rectangle bounds = new Rectangle(popup.bounds());
            bounds.grow(MARGIN, MARGIN);
            crop = crop.union(bounds).intersection(new Rectangle(0, 0,
                    Math.max(root.getWidth(), bounds.x + bounds.width),
                    Math.max(root.getHeight(), bounds.y + bounds.height)));
        }
        return new Picture(root, crop, shot.callouts.stream().map(callout -> callout.apply(ui)).toList(), ui, popup);
    }

    /**
     * Shows the balloon of the notification which LSP4IJ makes of the window/showMessage of the user guide, expanded,
     * as the IDE shows it at the width of its balloons, and painted as the balloon paints it in its window, which a
     * test can't show.
     */
    private @NotNull Picture showInstallerOutput() {
        String serverDist = HOME + "/.lsp4ij/lsp/typescript-language-server";
        // As the TypeScript Language Server template's installer prints it, with its lines and their content types
        DialogWrapper dialog = InstallerOutputDialogs.create(getProject(), "TypeScript Language Server", List.of(
                new PrintedText("TypeScript Language Server\n", ConsoleViewContentType.NORMAL_OUTPUT),
                new PrintedText("\n- Step: Create the package.json of TypeScript Language Server\n",
                        ConsoleViewContentType.LOG_INFO_OUTPUT),
                new PrintedText("> npm init -y --init-module=.none --workspaces=false\n",
                        ConsoleViewContentType.NORMAL_OUTPUT),
                new PrintedText("Working directory: " + serverDist + "\n", ConsoleViewContentType.SYSTEM_OUTPUT),
                new PrintedText("PATH: /usr/local/bin:/usr/bin:/bin\n", ConsoleViewContentType.SYSTEM_OUTPUT),
                new PrintedText("Wrote to " + serverDist + """
                        /package.json:

                        {
                          "name": "typescript-language-server",
                          "version": "1.0.0",
                          "description": "",
                          "main": "index.js",
                          "scripts": {
                            "test": "echo \\"Error: no test specified\\" && exit 1"
                          },
                          "keywords": [],
                          "author": "",
                          "license": "ISC",
                          "type": "commonjs"
                        }

                        """, ConsoleViewContentType.NORMAL_OUTPUT),
                new PrintedText("Exit code: 0\n", ConsoleViewContentType.SYSTEM_OUTPUT),
                new PrintedText("\n- Step: Install TypeScript Language Server\n",
                        ConsoleViewContentType.LOG_INFO_OUTPUT),
                new PrintedText("> npm install typescript-language-server@latest typescript@6 --force"
                        + " --workspaces=false\n",
                        ConsoleViewContentType.NORMAL_OUTPUT),
                new PrintedText("Working directory: " + serverDist + "\n", ConsoleViewContentType.SYSTEM_OUTPUT),
                new PrintedText("PATH: /usr/local/bin:/usr/bin:/bin\n", ConsoleViewContentType.SYSTEM_OUTPUT),
                new PrintedText("\n", ConsoleViewContentType.NORMAL_OUTPUT),
                new PrintedText("added 4 packages in 2s\n", ConsoleViewContentType.NORMAL_OUTPUT),
                new PrintedText("Exit code: 0\n", ConsoleViewContentType.SYSTEM_OUTPUT),
                new PrintedText("\n- Step: Configure TypeScript Language Server command\n",
                        ConsoleViewContentType.LOG_INFO_OUTPUT),
                new PrintedText("Start server command=\"" + serverDist
                        + "/node_modules/.bin/typescript-language-server\" --stdio\n",
                        ConsoleViewContentType.NORMAL_OUTPUT)));
        cleanups.push(() -> dialog.close(DialogWrapper.CANCEL_EXIT_CODE));
        var console = (ConsoleViewImpl) InstallerOutputDialogs.getConsole(dialog);
        console.flushDeferredText();
        // Without a window, the console is under the topmost parent of the content of the dialog
        Component content = console.getComponent();
        while (content.getParent() != null) {
            content = content.getParent();
        }
        JPanel root = show((JComponent) content, INSTALLER_OUTPUT_WIDTH, INSTALLER_OUTPUT_HEIGHT);
        Ui ui = new Ui(root);
        assertTrue("the console shows what the installation printed", console.getText().contains("added 4 packages"));
        return new Picture(root, new Rectangle(0, 0, root.getWidth(), root.getHeight()), List.of(), ui);
    }

    private @NotNull Picture showNotification() throws InterruptedException {
        // The style sheet which the IDE gives the HTML of its components as it starts, which the application of the
        // tests has none of: without it, the code of a message, as Cargo.toml, isn't in the font of the editor
        var styleSheet = new StyleSheet();
        styleSheet.addRule(LafCssProviderKt.getCssForCurrentLaf());
        styleSheet.addRule(BuildersKt.runBlocking(EmptyCoroutineContext.INSTANCE,
                (scope, continuation) -> LafCssProviderKt.getCssForCurrentEditorScheme(continuation)));
        Object previousStyleSheet = UIManager.getDefaults().get(GLOBAL_STYLE_SHEET);
        UIManager.getDefaults().put(GLOBAL_STYLE_SHEET, styleSheet);
        cleanups.push(() -> UIManager.getDefaults().put(GLOBAL_STYLE_SHEET, previousStyleSheet));
        var notifications = new ArrayList<Notification>();
        Disposable disposable = Disposer.newDisposable();
        cleanups.push(() -> Disposer.dispose(disposable));
        getProject().getMessageBus().connect(disposable).subscribe(Notifications.TOPIC, new Notifications() {
            @Override
            public void notify(@NotNull Notification notification) {
                notifications.add(notification);
            }
        });
        ServerMessageHandler.showMessage("Rust Analyzer", new MessageParams(MessageType.Error, SHOW_MESSAGE),
                getProject());
        assertSize(1, notifications);
        Notification notification = notifications.getFirst();
        cleanups.push(notification::expire);
        var layoutData = new BalloonLayoutData();
        layoutData.project = getProject();
        // The balloons of a window are laid out again as one of them is expanded, and this one has no window
        layoutData.doLayout = () -> {};
        var balloon = (BalloonImpl) NotificationsManagerImpl.createBalloon((JComponent) null, notification, false,
                false, new Ref<>(layoutData), disposable);
        // The whole message, as the user guide gives it: the balloon shows two lines of it until it is expanded
        new Ui(balloon.getContent())
                .find(LinkLabel.class, link -> link.getIcon() == AllIcons.Ide.Notification.Expand)
                .doClick();
        var shape = new BalloonShape(balloon);
        JPanel root = show(shape, shape.getPreferredSize().width + 2 * MARGIN,
                shape.getPreferredSize().height + 2 * MARGIN);
        Ui ui = new Ui(root);
        // The link of the message is an action under it
        ui.find(LinkLabel.class, link -> "linkedProjects".equals(link.getText()));
        return new Picture(root, new Rectangle(0, 0, root.getWidth(), root.getHeight()), List.of(), ui);
    }

    /**
     * Selects the tab of the given title of the page of a server, and, for its Mappings tab, the file name patterns.
     *
     * @param debugAdapter whether the server is a debug adapter, whose Server tab has a log pattern
     *
     * @return the tabs of the page.
     */
    private static @NotNull JBTabbedPane selectTab(@NotNull Ui ui, @NotNull String tab, boolean debugAdapter) {
        // The page of the language servers has a Configuration tab too, beside its Servers tab
        JBTabbedPane tabs = ui.find(JBTabbedPane.class,
                pane -> pane.indexOfTab(tab) >= 0 && pane.indexOfTab("Servers") < 0);
        tabs.setSelectedIndex(tabs.indexOfTab(tab));
        if (tab.equals("Mappings")) {
            // The file name patterns, which every IDE knows, rather than file types which the IDE of the tests may not
            JBTabbedPane mappings = ui.find(JBTabbedPane.class, pane -> fileNamePatternsTab(pane) >= 0);
            mappings.setSelectedIndex(fileNamePatternsTab(mappings));
        }
        layOut(ui.root());
        if (debugAdapter && tab.equals("Server")) {
            // The log pattern from its start, which the guides then give in full: its text leaves the caret at its
            // end, which a pattern longer than the field, as the one of Ruby Debug, shows instead
            ui.logPatternField().setCaretPosition(0);
        }
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        layOut(ui.root());
        return tabs;
    }

    private static int fileNamePatternsTab(@NotNull JBTabbedPane pane) {
        return IntStream.range(0, pane.getTabCount())
                .filter(index -> pane.getTitleAt(index).startsWith("File name patterns"))
                .findFirst()
                .orElse(-1);
    }

    /**
     * Shows the given component, as a dialog would: in a root pane with a glass pane, which the splitters need, with a
     * peer for its editors, which paint nothing without one, and laid out at the given width, and at its preferred
     * height for a negative height.
     */
    private @NotNull JPanel show(@NotNull JComponent component, int width, int height) {
        hideLocalDirectories(component);
        JPanel root = new JPanel(new BorderLayout());
        root.setBorder(JBUI.Borders.empty(MARGIN));
        root.add(component, BorderLayout.CENTER);
        var rootPane = new JRootPane();
        rootPane.setGlassPane(new GlassPane());
        rootPane.setContentPane(root);
        // A root pane needs a parent to be shown
        JPanel window = new JPanel(new BorderLayout());
        window.add(rootPane, BorderLayout.CENTER);
        window.addNotify();
        cleanups.push(window::removeNotify);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        window.setSize(width, height >= 0 ? height : 1000);
        layOut(window);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        if (height < 0) {
            // Higher than its content, so that its scroll pane shows no scroll bar: the screenshot crops it
            window.setSize(width, root.getPreferredSize().height + 600);
        }
        layOut(window);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        layOut(window);
        return root;
    }

    /**
     * Shows the examples of the documentation instead of the directories of the one who makes the screenshots, and of
     * the project of the tests, which may be in it, in the previews of the commands, which expand $USER_HOME$ and
     * $PROJECT_DIR$.
     */
    private void hideLocalDirectories(@NotNull JComponent component) {
        var directories = List.of(Map.entry(Objects.requireNonNull(getProject().getBasePath()), PROJECT),
                Map.entry(System.getProperty("user.home"), HOME));
        Ui.descendants(component)
                .filter(JLabel.class::isInstance)
                .map(JLabel.class::cast)
                .filter(label -> label.getText() != null)
                .forEach(label -> directories.forEach(directory ->
                        label.setText(label.getText().replace(directory.getKey(), directory.getValue()))));
    }

    /**
     * The glass pane of the root pane of a screenshot, which a splitter asks for its divider.
     */
    private static final class GlassPane extends JPanel implements IdeGlassPane {

        private GlassPane() {
            setOpaque(false);
            setVisible(false);
        }

        @Override
        public void addMousePreprocessor(@NotNull MouseListener listener, @NotNull Disposable parent) {
        }

        @Override
        public void addMouseListener(@NotNull MouseListener listener, @NotNull CoroutineScope coroutineScope) {
        }

        @Override
        public void addMouseMotionPreprocessor(@NotNull MouseMotionListener listener, @NotNull Disposable parent) {
        }

        @Override
        public void addPainter(@Nullable Component component, @NotNull Painter painter, @NotNull Disposable parent) {
        }

        @Override
        public void setCursor(@Nullable Cursor cursor, @NotNull Object requestor) {
        }
    }

    /**
     * A balloon as its window shows it: its content in its shape, with the border and the shadow around it which the
     * balloon paints, at the width at which the IDE lays out the balloons of notifications.
     */
    private static final class BalloonShape extends JComponent {

        private final @NotNull BalloonImpl balloon;
        private final @NotNull JComponent content;

        private BalloonShape(@NotNull BalloonImpl balloon) {
            this.balloon = balloon;
            this.content = balloon.getContent();
            add(content);
            Insets shadow = balloon.getShadowBorderInsets();
            setPreferredSize(new Dimension(BalloonLayoutConfiguration.FixedWidth(),
                    content.getPreferredSize().height + shadow.top + shadow.bottom));
        }

        @Override
        public void doLayout() {
            Rectangle bounds = new Rectangle(getWidth(), getHeight());
            JBInsets.removeFrom(bounds, balloon.getShadowBorderInsets());
            content.setBounds(bounds);
        }

        @Override
        protected void paintComponent(Graphics g) {
            var border = Objects.requireNonNull(balloon.getShadowBorderProvider());
            border.paintShadow(this, g);
            border.paintBorder(content.getBounds(), (Graphics2D) g);
        }
    }

    private static void layOut(@NotNull Component component) {
        component.doLayout();
        if (component instanceof Container container) {
            for (Component child : container.getComponents()) {
                layOut(child);
            }
        }
    }

    private @NotNull BufferedImage paint(@NotNull Picture picture) {
        Rectangle crop = picture.crop();
        var image = new BufferedImage(crop.width * SCALE, crop.height * SCALE, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        try {
            g.scale(SCALE, SCALE);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.translate(-crop.x, -crop.y);
            g.setColor(UIManager.getColor("Panel.background"));
            g.fillRect(crop.x, crop.y, crop.width, crop.height);
            picture.root().printAll(g);
            Popup popup = picture.popup();
            if (popup != null) {
                Graphics2D popupGraphics = (Graphics2D) g.create(popup.bounds().x, popup.bounds().y,
                        popup.bounds().width, popup.bounds().height);
                try {
                    popup.content().printAll(popupGraphics);
                } finally {
                    popupGraphics.dispose();
                }
            }
            g.setColor(CALLOUT_COLOR);
            g.setStroke(new BasicStroke(CALLOUT_WIDTH));
            for (Rectangle callout : picture.callouts()) {
                g.drawRoundRect(callout.x - CALLOUT_GAP, callout.y - CALLOUT_GAP,
                        callout.width + 2 * CALLOUT_GAP, callout.height + 2 * CALLOUT_GAP, CALLOUT_ARC, CALLOUT_ARC);
            }
        } finally {
            g.dispose();
        }
        return image;
    }

    /**
     * Deletes the folder {@code .lsp4ij} of the project, which the servers of the project which a screenshot created
     * leave once they are removed, with the folders of their kinds.
     */
    private void deleteTheFolderOfTheProject() {
        Path folder = Objects.requireNonNull(ProjectServersLoader.getFolder(getProject()));
        if (Files.exists(folder)) {
            FileUtil.delete(folder.toFile());
            assertFalse(Files.exists(folder));
        }
        VirtualFile parent = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folder.getParent());
        if (parent != null) {
            VfsUtil.markDirtyAndRefresh(false, true, true, parent);
        }
    }

    private void cleanUp() {
        while (!cleanups.isEmpty()) {
            cleanups.pop().run();
        }
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
    }

    // Debug adapters

    /**
     * Creates the debug adapter of the given template in the settings, as New… and the dialog of the settings do.
     */
    private @NotNull UserDefinedDebugAdapterServerDefinition createDebugAdapter(@NotNull String templateId) {
        DAPTemplate template = DAPTemplateManager.getInstance().findTemplateById(templateId);
        assertNotNull("The " + templateId + " template is bundled", template);
        // A fixed id, as the dialog's random one, so that the screenshots don't change from one run to the next
        String id = UUID.nameUUIDFromBytes(templateId.getBytes(StandardCharsets.UTF_8)).toString();
        var debugAdapter = new UserDefinedDebugAdapterServerDefinition(id, template.getName(),
                Objects.requireNonNullElse(template.getProgramArgs(), ""), template.getLanguageMappings(),
                template.getFileTypeMappings());
        debugAdapter.setUrl(template.getUrl());
        var envData = template.getEnvData();
        if (envData != null) {
            debugAdapter.setUserEnvironmentVariables(envData.getEnvs());
            debugAdapter.setIncludeSystemEnvironmentVariables(envData.isPassParentEnvs());
        }
        debugAdapter.setConnectTimeout(template.getConnectTimeout());
        debugAdapter.setDebugServerReadyPattern(template.getDebugServerReadyPattern());
        debugAdapter.setLaunchConfigurations(template.getLaunchConfigurations());
        debugAdapter.setAttachAddress(Objects.requireNonNullElse(template.getAttachAddress(), ""));
        debugAdapter.setAttachPort(Objects.requireNonNullElse(template.getAttachPort(), ""));
        debugAdapter.setAttachStartServer(template.isAttachStartServer());
        debugAdapter.setInstallerConfiguration(template.getInstallerConfiguration());
        // Its template, which the page of the settings compares it with (#2604)
        debugAdapter.setTemplateId(templateId);
        debugAdapter.setTemplateBase(DAPTemplateBase.of(template));
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(debugAdapter);
        cleanups.push(() -> DebugAdapterManager.getInstance().removeDebugAdapterServer(debugAdapter));
        return debugAdapter;
    }

    /**
     * Creates the language server of the given template in the settings, as the New Language Server dialog does.
     */
    private @NotNull UserDefinedLanguageServerDefinition createLanguageServer(@NotNull String templateId) {
        LanguageServerTemplate template = LanguageServerTemplateManager.getInstance().findTemplateById(templateId);
        assertNotNull("The " + templateId + " template is bundled", template);
        var languageServer = newLanguageServer(template);
        var registry = LanguageServersRegistry.getInstance();
        registry.addServerDefinition(getProject(), languageServer, mappingsOf(template));
        cleanups.push(() -> registry.removeServerDefinition(getProject(), languageServer));
        return languageServer;
    }

    /**
     * Returns the mappings of the given template, as the New Language Server dialog takes them.
     */
    private static @NotNull List<ServerMappingSettings> mappingsOf(@NotNull LanguageServerTemplate template) {
        var mappings = new ServerMappingsPanel(new FormPanelBuilder(), true);
        mappings.refreshMappings(template);
        return mappings.getAllMappings();
    }

    /**
     * Returns the language server of the given template, as the New Language Server dialog makes it.
     */
    private static @NotNull UserDefinedLanguageServerDefinition newLanguageServer(@NotNull LanguageServerTemplate template) {
        String templateId = template.getId();
        var envData = template.getEnvData();
        // A fixed id, as for a debug adapter
        String id = UUID.nameUUIDFromBytes(templateId.getBytes(StandardCharsets.UTF_8)).toString();
        var languageServer = new UserDefinedLanguageServerDefinition(id, templateId, template.getName(),
                template.getUrl(), "", Objects.requireNonNullElse(template.getProgramArgs(), ""),
                template.getWorkingDir(), envData != null ? envData.getEnvs() : Map.of(),
                envData == null || envData.isPassParentEnvs(), template.getConfiguration(),
                template.isExpandConfiguration(), template.getConfigurationSchema(),
                template.getInitializationOptions(), template.getExperimental(), template.getClientConfiguration(),
                template.getInstallerConfiguration(),
                Objects.requireNonNullElse(template.getWorkspaceFolderConfiguration(), ""));
        languageServer.setTransport(template.getTransport());
        languageServer.setInputs(template.getInputs());
        languageServer.setTemplateBase(LanguageServerTemplateBase.of(template));
        return languageServer;
    }

    /**
     * Creates the language server of the given template in the project, which shares it in {@code .lsp4ij/lsp}, as the
     * New Language Server dialog does with This project (#2588).
     */
    private @NotNull ProjectUserDefinedLanguageServerDefinition createProjectLanguageServer(@NotNull String templateId) {
        LanguageServerTemplate template = LanguageServerTemplateManager.getInstance().findTemplateById(templateId);
        assertNotNull("The " + templateId + " template is bundled", template);
        var model = ProjectLanguageServerModel.of(newLanguageServer(template)).toBuilder()
                .mappings(mappingsOf(template))
                .build();
        var servers = ProjectLanguageServers.getInstance(getProject());
        var created = servers.create(model, Map.of());
        assertNull(templateId + " must be written to the project", created.failure());
        var projectServer = Objects.requireNonNull(created.definition());
        // Then .lsp4ij, which the light project of the next tests would otherwise keep, which groups their lists
        cleanups.push(this::deleteTheFolderOfTheProject);
        cleanups.push(() -> assertNull(templateId + " must be removed from the project", servers.remove(projectServer)));
        return projectServer;
    }

    /**
     * Creates the debug adapter of the given template in the project, which shares it in {@code .lsp4ij/dap}, as the
     * New Debug Adapter Server dialog does with This project (#2588), with the id which {@link #createDebugAdapter}
     * gives the one of the IDE, which it replaces in this project.
     */
    private @NotNull ProjectUserDefinedDebugAdapterServerDefinition createProjectDebugAdapter(@NotNull String templateId) {
        var ideAdapter = createDebugAdapter(templateId);
        // Only its values: the debug adapter of the IDE of its id, if the screenshot lists it, is created next
        DebugAdapterManager.getInstance().removeDebugAdapterServer(ideAdapter);
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var created = adapters.create(ProjectDebugAdapterModel.of(ideAdapter));
        assertNull(templateId + " must be written to the project", created.failure());
        var projectAdapter = Objects.requireNonNull(created.definition());
        // Then .lsp4ij, which the light project of the next tests would otherwise keep, which groups their lists
        cleanups.push(this::deleteTheFolderOfTheProject);
        cleanups.push(() -> assertNull(templateId + " must be removed from the project", adapters.remove(projectAdapter)));
        return projectAdapter;
    }

    /**
     * Creates a debug adapter which a plugin brings, as the TypeScript one of the developer guide.
     */
    private @NotNull DebugAdapterServerDefinition createPluginDebugAdapter(@NotNull String id, @NotNull String name) {
        var debugAdapter = new DebugAdapterServerDefinition(id, name) {

            @Override
            protected @NotNull DebugAdapterDescriptorFactory createFactory() {
                return new DebugAdapterDescriptorFactory() {
                };
            }

            @Override
            protected List<ServerMapping> getServerMappings() {
                return List.of();
            }
        };
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(debugAdapter);
        cleanups.push(() -> DebugAdapterManager.getInstance().removeDebugAdapterServer(debugAdapter));
        return debugAdapter;
    }

    /**
     * Returns the id of the debug configuration of the given name of the debug adapter of the given run configuration.
     */
    private static @NotNull String idOf(@NotNull DAPRunConfiguration configuration, @NotNull String name) {
        var debugAdapter = (UserDefinedDebugAdapterServerDefinition) configuration.getOptions().getDebugAdapterServer();
        assertNotNull(debugAdapter);
        return debugAdapter.getLaunchConfigurations().stream()
                .filter(debugConfiguration -> name.equals(debugConfiguration.getName()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No debug configuration " + name))
                .getId();
    }

    private static @NotNull String firstId(@NotNull DebugAdapterServerDefinition debugAdapter,
                                           @NotNull DebugMode debugMode) {
        var first = DAPRunConfigurationOptions.findDebugConfiguration(debugAdapter, debugMode, "");
        return first != null ? first.getId() : "";
    }

    private static @Nullable Path getImagesDirectory() {
        return Optional.ofNullable(System.getenv(IMAGES_DIRECTORY_VARIABLE))
                .filter(directory -> !directory.isBlank())
                .map(Path::of)
                .orElse(null);
    }

    // Finding what a rectangle points at

    /**
     * Finds the components of a page, and their bounds in it.
     */
    private record Ui(@NotNull JComponent root) {

        /**
         * Returns the component of the given type which is shown, if there is one.
         */
        <T extends Component> @NotNull Optional<T> findShown(@NotNull Class<T> type) {
            return descendants(root)
                    .filter(type::isInstance)
                    .map(type::cast)
                    .filter(Ui::isShown)
                    .findFirst();
        }

        <T extends Component> @NotNull T find(@NotNull Class<T> type, @NotNull Predicate<T> filter) {
            return descendants(root)
                    .filter(type::isInstance)
                    .map(type::cast)
                    .filter(Component::isVisible)
                    .filter(filter)
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("No " + type.getSimpleName() + " found"));
        }

        private static @NotNull Stream<Component> descendants(@NotNull Component component) {
            Stream<Component> children = component instanceof Container container
                    ? Stream.of(container.getComponents()).flatMap(Ui::descendants)
                    : Stream.empty();
            return Stream.concat(Stream.of(component), children);
        }

        @NotNull Rectangle bounds(@NotNull Component component) {
            return SwingUtilities.convertRectangle(component.getParent(), component.getBounds(), root);
        }

        /**
         * Returns the bounds of the label with the given text.
         */
        @NotNull Rectangle label(@NotNull String text) {
            return bounds(labelComponent(text));
        }

        private @NotNull JLabel labelComponent(@NotNull String text) {
            return find(JLabel.class, label -> text.equals(label.getText()) && isShown(label));
        }

        /**
         * Returns the bounds of the first text which starts with the given one, as a hint.
         */
        @NotNull Rectangle textStartingWith(@NotNull String text) {
            return bounds(find(JComponent.class, component -> isShown(component) && textOf(component)
                    .filter(t -> t.replaceAll("<[^>]+>", "").trim().startsWith(text)).isPresent()));
        }

        /**
         * Returns the bounds of the component which the label with the given text labels.
         */
        @NotNull Rectangle labelled(@NotNull String text) {
            return bounds(labelledComponent(text));
        }

        private @NotNull Component labelledComponent(@NotNull String text) {
            return Objects.requireNonNull(labelComponent(text).getLabelFor(), () -> text + " labels nothing");
        }

        @NotNull Rectangle button(@NotNull String text) {
            return bounds(find(AbstractButton.class, button -> text.equals(button.getText()) && isShown(button)));
        }

        /**
         * Returns the bounds of the button of a toolbar whose action has the given text, as the + of a list.
         */
        @NotNull Rectangle action(@NotNull String text) {
            return bounds(find(ActionButton.class, button -> text.equals(button.getAction().getTemplateText())
                    && isShown(button)));
        }

        @NotNull Rectangle link(@NotNull String text) {
            return bounds(find(HyperlinkLabel.class, link -> text.equals(link.getText()) && isShown(link)));
        }

        /**
         * Returns the bounds of the component which follows the one at the given bounds on its row, as the field of
         * a radio button.
         */
        @NotNull Rectangle next(@NotNull Rectangle bounds) {
            return descendants(root)
                    .filter(Component::isVisible)
                    .filter(component -> component instanceof JTextField || component instanceof JComboBox<?>)
                    .map(this::bounds)
                    .filter(other -> other.x >= bounds.x + bounds.width
                            && other.y < bounds.y + bounds.height && other.y + other.height > bounds.y)
                    .min(Comparator.comparingInt(other -> other.x))
                    .orElseThrow(() -> new AssertionError("Nothing follows " + bounds));
        }

        /**
         * Returns the bounds of the address and the port of an attach, with their labels and their previews.
         */
        @NotNull Rectangle attachFields() {
            Rectangle bounds = union(label("Address:"), label("Port:"));
            for (String text : List.of("Address:", "Port:")) {
                if (labelComponent(text).getLabelFor() instanceof Container fieldAndPreview) {
                    Stream.of(fieldAndPreview.getComponents())
                            .filter(Component::isVisible)
                            .filter(component -> component.getWidth() > 0)
                            .map(this::bounds)
                            .forEach(bounds::add);
                }
            }
            return bounds;
        }

        /**
         * Returns the bounds of the command of a debug adapter on its settings page, with its label, and with the preview
         * below it, which shows the command with its macros expanded, when it has some.
         */
        @NotNull Rectangle commandLine() {
            var commandLine = find(CommandLineWidget.class, widget -> true);
            Component scrollPane = Objects.requireNonNullElse(
                    SwingUtilities.getAncestorOfClass(JScrollPane.class, commandLine), commandLine);
            Rectangle bounds = bounds(scrollPane);
            descendants(root)
                    .filter(JLabel.class::isInstance)
                    .map(JLabel.class::cast)
                    .filter(label -> label.getLabelFor() == scrollPane && label.getText() != null
                            && !label.getText().isBlank())
                    .map(this::bounds)
                    .forEach(bounds::add);
            return bounds;
        }

        /**
         * Returns the bounds of the log pattern which the client waits for, with its radio button, on the settings page
         * of a debug adapter.
         */
        @NotNull Rectangle logPattern() {
            Rectangle radioButton = button("Log pattern before proceeding:");
            return union(radioButton, next(radioButton));
        }

        /**
         * Returns the field of the log pattern which the client waits for, on the settings page of a debug adapter.
         */
        @NotNull JTextField logPatternField() {
            Rectangle field = next(button("Log pattern before proceeding:"));
            return find(JTextField.class, textField -> bounds(textField).equals(field));
        }

        /**
         * Returns the bounds of the DAP parameters which are shown.
         */
        @NotNull Rectangle json() {
            return bounds(find(JsonTextField.class, Ui::isShown));
        }

        /**
         * Returns the bottom of the lowest component which the given one shows.
         */
        int contentBottom(@NotNull JComponent component) {
            return descendants(component)
                    .filter(c -> c instanceof Container container && container.getComponentCount() == 0)
                    .filter(Ui::isShown)
                    .filter(c -> c.getHeight() > 0)
                    .map(this::bounds)
                    .mapToInt(bounds -> bounds.y + bounds.height)
                    .max()
                    .orElseThrow();
        }

        /**
         * Returns the bottom of the lowest field, label or link which the page shows: not of an empty panel, as the one
         * which takes the height of the page below the options of a fragmented editor (#2557), nor of a scroll bar.
         */
        int formBottom() {
            return descendants(root)
                    .filter(c -> c instanceof Container container && container.getComponentCount() == 0)
                    .filter(c -> !(c instanceof JPanel) && !(c instanceof JScrollBar))
                    .filter(Ui::isShown)
                    .filter(c -> c.getHeight() > 0)
                    .map(this::bounds)
                    .mapToInt(bounds -> bounds.y + bounds.height)
                    .max()
                    .orElseThrow();
        }

        @NotNull Rectangle union(@NotNull Rectangle first, @NotNull Rectangle... others) {
            Rectangle union = new Rectangle(first);
            Stream.of(others).forEach(union::add);
            return union;
        }

        private static boolean isShown(@NotNull Component component) {
            for (Component c = component; c != null; c = c.getParent()) {
                if (!c.isVisible()) {
                    return false;
                }
            }
            return true;
        }

        private static @NotNull Optional<String> textOf(@NotNull Component component) {
            return switch (component) {
                case JLabel label -> Optional.ofNullable(label.getText());
                case JEditorPane pane -> Optional.ofNullable(pane.getText());
                default -> Optional.empty();
            };
        }
    }

    // The theme of the screenshots

    /**
     * The New UI with its Dark theme, its Inter font and its icons, which the screenshots of the documentation show,
     * instead of the look and feel of the tests, which it restores when it is closed, as the other tests of the JVM
     * share it.
     */
    private static final class DocumentationTheme implements AutoCloseable {

        private final @NotNull LookAndFeel previousLookAndFeel;
        private final @NotNull EditorColorsScheme previousScheme;
        private final @NotNull Disposable registry = Disposer.newDisposable();

        private DocumentationTheme() {
            previousLookAndFeel = UIManager.getLookAndFeel();
            previousScheme = EditorColorsManager.getInstance().getGlobalScheme();
        }

        static @NotNull DocumentationTheme install() throws Exception {
            var theme = new DocumentationTheme();
            try {
                theme.apply();
            } catch (Exception | Error e) {
                theme.close();
                throw e;
            }
            return theme;
        }

        private void apply() throws Exception {
            // The icons of the IDE, which the static initializer of the test activated
            assertFalse("The screenshots are made by this test alone, in a JVM of its own: another test started the "
                    + "application with the icons of the tests, which paint nothing",
                    AllIcons.General.ChevronDown instanceof DummyIcon);
            IconLoader.setUseDarkIcons(true);
            Registry.get("ide.experimental.ui").setValue(true, registry);
            // The application of the tests has no themes: its LafManager is a headless one
            var dark = UiThemeProviderListManager.Companion.getInstance().findThemeById("ExperimentalDark");
            assertNotNull("The Dark theme of the New UI", dark);
            LookAndFeel base = LookAndFeelThemeAdapterKt.createBaseLaF();
            base.initialize();
            UIManager.setLookAndFeel(new LookAndFeelThemeAdapter(base, dark));
            // The font of the New UI, which the JBR of the tests has
            if (List.of(GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames())
                    .contains("Inter")) {
                var defaults = UIManager.getLookAndFeelDefaults();
                for (Object key : List.copyOf(defaults.keySet())) {
                    if (defaults.get(key) instanceof Font font) {
                        defaults.put(key, new FontUIResource("Inter", font.getStyle(), 13));
                    }
                }
            }
            // The colors of the editors, as the JSON of the DAP parameters
            var colors = EditorColorsManager.getInstance();
            var scheme = new EditorColorsSchemeImpl(colors.getScheme("Darcula"));
            try (var in = UIThemeLookAndFeelInfoImpl.class.getClassLoader()
                    .getResourceAsStream("themes/expUI/expUI_darkScheme.xml")) {
                assertNotNull("The colors of the editors of the New UI Dark theme", in);
                scheme.readExternal(JDOMUtil.load(in));
            }
            colors.setGlobalScheme(scheme);
        }

        @Override
        public void close() {
            EditorColorsManager.getInstance().setGlobalScheme(previousScheme);
            try {
                UIManager.setLookAndFeel(previousLookAndFeel);
            } catch (UnsupportedLookAndFeelException e) {
                throw new IllegalStateException(e);
            }
            IconLoader.setUseDarkIcons(false);
            Disposer.dispose(registry);
        }
    }
}
