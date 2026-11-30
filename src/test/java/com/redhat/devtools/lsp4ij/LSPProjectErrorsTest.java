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
package com.redhat.devtools.lsp4ij;

import com.intellij.analysis.problemsView.FileProblem;
import com.intellij.analysis.problemsView.ProblemsCollector;
import com.intellij.lang.annotation.HighlightSeverity;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.client.features.LSPDiagnosticFeature;
import com.redhat.devtools.lsp4ij.features.diagnostics.LSPProjectErrors;
import com.redhat.devtools.lsp4ij.features.diagnostics.LSPProjectErrorsProvider;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.eclipse.lsp4j.Diagnostic;
import org.eclipse.lsp4j.DiagnosticSeverity;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;

/**
 * The errors that a language server reports for a file are in the Problems window's Project Errors, for open and closed
 * files, and leave when their document is dropped or the server stops (#443).
 */
public class LSPProjectErrorsTest extends LSPCodeInsightFixtureTestCase {

    private static final Diagnostic ERROR = diagnostic("an error\nwith details", DiagnosticSeverity.Error, 1, 4);
    private static final Diagnostic WARNING = diagnostic("a warning", DiagnosticSeverity.Warning, 0, 0);

    public LSPProjectErrorsTest() {
        super("*.foo");
    }

    public void testTheErrorsOfAnOpenFileAreInProjectErrors() throws Exception {
        var wrapper = startTheServer();
        var other = myFixture.addFileToProject("other.foo", "other\nfile").getVirtualFile();
        wrapper.connect(other, new LanguageServerWrapper.LSPFileConnectionInfo(null, null, null, true))
                .get(1, TimeUnit.HOURS);

        wrapper.updateDiagnostics(other, LSPDocumentBase.PUBLISH_DIAGNOSTIC_IDENTIFIER, List.of(ERROR, WARNING), null);

        var errors = projectErrors(other);
        assertEquals("only the error, not the warning: " + errors, 1, errors.size());
        var error = errors.get(0);
        assertEquals("an error", error.getText());
        assertEquals(1, error.getLine());
        assertEquals(4, error.getColumn());
        assertEquals("an error\nwith details [E42] (" + wrapper.getServerDefinition().getDisplayName() + ")",
                error.getDescription());
    }

    public void testTheErrorsOfAClosedFileAreInProjectErrors() throws Exception {
        var wrapper = startTheServer();
        var other = myFixture.addFileToProject("other.foo", "other\nfile").getVirtualFile();

        wrapper.updateDiagnostics(other, LSPDocumentBase.PUBLISH_DIAGNOSTIC_IDENTIFIER, List.of(ERROR), null);

        assertEquals(List.of("other.foo:2:5: an error"), names(other));
    }

    public void testAReportWithoutErrorsTakesTheErrorsOutOfProjectErrors() throws Exception {
        var wrapper = startTheServer();
        var other = myFixture.addFileToProject("other.foo", "other\nfile").getVirtualFile();
        wrapper.updateDiagnostics(other, LSPDocumentBase.PUBLISH_DIAGNOSTIC_IDENTIFIER, List.of(ERROR), null);
        assertEquals(1, projectErrors(other).size());

        wrapper.updateDiagnostics(other, LSPDocumentBase.PUBLISH_DIAGNOSTIC_IDENTIFIER, List.of(WARNING), null);

        assertEquals(List.of(), names(other));
    }

    public void testTheErrorsOfAFileThatClosesLeaveProjectErrorsUntilTheServerReportsItsClosedDocument() throws Exception {
        var wrapper = startTheServer();
        var other = myFixture.addFileToProject("other.foo", "other\nfile").getVirtualFile();
        wrapper.connect(other, new LanguageServerWrapper.LSPFileConnectionInfo(null, null, null, true))
                .get(1, TimeUnit.HOURS);
        wrapper.updateDiagnostics(other, LSPDocumentBase.PUBLISH_DIAGNOSTIC_IDENTIFIER, List.of(ERROR), null);
        assertEquals(1, projectErrors(other).size());

        wrapper.disconnect(other, false);
        assertEquals("no error once the file closes", List.of(), names(other));

        wrapper.updateDiagnostics(other, LSPDocumentBase.PUBLISH_DIAGNOSTIC_IDENTIFIER, List.of(ERROR), null);
        assertEquals("the error of the closed document", 1, projectErrors(other).size());
    }

    public void testTheErrorsOfAClosedFileThatOpensLeaveProjectErrorsUntilTheServerReportsItsOpenedDocument() throws Exception {
        var wrapper = startTheServer();
        var other = myFixture.addFileToProject("other.foo", "other\nfile").getVirtualFile();
        wrapper.updateDiagnostics(other, LSPDocumentBase.PUBLISH_DIAGNOSTIC_IDENTIFIER, List.of(ERROR), null);
        assertEquals(1, projectErrors(other).size());

        // Its closed document is dropped, and its opened document has no diagnostics yet
        wrapper.connect(other, new LanguageServerWrapper.LSPFileConnectionInfo(null, null, null, true))
                .get(1, TimeUnit.HOURS);

        assertEquals(List.of(), names(other));
    }

    public void testTheErrorsOfAServerThatStopsLeaveProjectErrors() throws Exception {
        var wrapper = startTheServer();
        var opened = myFixture.addFileToProject("opened.foo", "opened\nfile").getVirtualFile();
        var closed = myFixture.addFileToProject("closed.foo", "closed\nfile").getVirtualFile();
        wrapper.connect(opened, new LanguageServerWrapper.LSPFileConnectionInfo(null, null, null, true))
                .get(1, TimeUnit.HOURS);
        wrapper.updateDiagnostics(opened, LSPDocumentBase.PUBLISH_DIAGNOSTIC_IDENTIFIER, List.of(ERROR), null);
        wrapper.updateDiagnostics(closed, LSPDocumentBase.PUBLISH_DIAGNOSTIC_IDENTIFIER, List.of(ERROR), null);
        assertEquals(1, projectErrors(opened).size());
        assertEquals(1, projectErrors(closed).size());

        wrapper.stop();

        PlatformTestUtil.waitWithEventsDispatching("the errors of the stopped server must leave Project Errors",
                () -> projectErrors(opened).isEmpty() && projectErrors(closed).isEmpty(), IN_MEMORY_TIMEOUT_SECONDS);
    }

    public void testAServerThatDoesNotReportTheProblemsOfAFileHasNoErrorInProjectErrors() throws Exception {
        var project = myFixture.getProject();
        var silent = new MockLanguageServerDefinition("problems-not-reported", false) {
            @Override
            public @NotNull LSPClientFeatures createClientFeatures() {
                return new LSPClientFeatures().setDiagnosticFeature(new LSPDiagnosticFeature() {
                    @Override
                    public boolean canReportProblem(@NotNull VirtualFile file) {
                        return false;
                    }
                });
            }
        };
        LanguageServersRegistry.getInstance().addServerDefinition(project, silent,
                List.of(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.foo"), null)));
        try {
            var main = myFixture.configureByText("main.foo", "main");
            var wrappers = LanguageServiceAccessor.getInstance(project).getLanguageServers(main, null, null)
                    .get(1, TimeUnit.HOURS);
            var reporting = wrappers.stream().map(server -> server.getServerWrapper())
                    .filter(wrapper -> wrapper.getServerDefinition() != silent).findFirst().orElseThrow();
            var silentWrapper = wrappers.stream().map(server -> server.getServerWrapper())
                    .filter(wrapper -> wrapper.getServerDefinition() == silent).findFirst().orElseThrow();
            var other = myFixture.addFileToProject("other.foo", "other\nfile").getVirtualFile();

            silentWrapper.updateDiagnostics(other, LSPDocumentBase.PUBLISH_DIAGNOSTIC_IDENTIFIER, List.of(ERROR), null);
            assertEquals("no error of the server that doesn't report the file's problems", List.of(), names(other));

            // The other server's error of the file is listed
            reporting.updateDiagnostics(other, LSPDocumentBase.PUBLISH_DIAGNOSTIC_IDENTIFIER, List.of(ERROR), null);
            assertEquals(List.of("other.foo:2:5: an error"), names(other));
        } finally {
            LanguageServersRegistry.getInstance().removeServerDefinition(project, silent);
        }
    }

    public void testTheErrorsThatAClientMakesOfWarningsLeaveProjectErrorsWithTheirDroppedDocument() throws Exception {
        var project = myFixture.getProject();
        // A client that makes every diagnostic an error: the closed document's warning is no error to the document
        var strict = new MockLanguageServerDefinition("warnings-are-errors", false) {
            @Override
            public @NotNull LSPClientFeatures createClientFeatures() {
                return new LSPClientFeatures().setDiagnosticFeature(new LSPDiagnosticFeature() {
                    @Override
                    public @Nullable HighlightSeverity getHighlightSeverity(@NotNull Diagnostic diagnostic) {
                        return HighlightSeverity.ERROR;
                    }
                });
            }
        };
        LanguageServersRegistry.getInstance().addServerDefinition(project, strict,
                List.of(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.foo"), null)));
        try {
            var main = myFixture.configureByText("main.foo", "main");
            var strictWrapper = LanguageServiceAccessor.getInstance(project).getLanguageServers(main, null, null)
                    .get(1, TimeUnit.HOURS).stream().map(server -> server.getServerWrapper())
                    .filter(wrapper -> wrapper.getServerDefinition() == strict).findFirst().orElseThrow();
            var other = myFixture.addFileToProject("other.foo", "other\nfile").getVirtualFile();
            strictWrapper.updateDiagnostics(other, LSPDocumentBase.PUBLISH_DIAGNOSTIC_IDENTIFIER, List.of(WARNING), null);
            assertEquals(List.of("other.foo:1:1: a warning"), names(other));

            // Its closed document is dropped, and its opened document has no diagnostics yet
            strictWrapper.connect(other, new LanguageServerWrapper.LSPFileConnectionInfo(null, null, null, true))
                    .get(1, TimeUnit.HOURS);

            assertEquals(List.of(), names(other));
        } finally {
            LanguageServersRegistry.getInstance().removeServerDefinition(project, strict);
        }
    }

    public void testAReportOvertakenByTheCloseOfItsFileListsNoError() throws Exception {
        var other = myFixture.addFileToProject("other.foo", "other\nfile").getVirtualFile();
        // The file closes once the report has selected its opened document, before the report lists its errors
        var wrapper = startAServerThatInterruptsAReport("closes-the-file", other,
                (interrupted, file) -> interrupted.disconnect(file, false));
        wrapper.connect(other, new LanguageServerWrapper.LSPFileConnectionInfo(null, null, null, true))
                .get(1, TimeUnit.HOURS);

        wrapper.updateDiagnostics(other, LSPDocumentBase.PUBLISH_DIAGNOSTIC_IDENTIFIER, List.of(ERROR), null);

        assertEquals("no error of a file that closed", List.of(), names(other));
    }

    public void testAReportOvertakenByTheStopOfItsServerListsNoError() throws Exception {
        var other = myFixture.addFileToProject("other.foo", "other\nfile").getVirtualFile();
        // The language server stops once the report has selected the file's closed document, before the report lists
        // its errors
        var wrapper = startAServerThatInterruptsAReport("stops-the-server", other,
                (interrupted, file) -> interrupted.stop());

        wrapper.updateDiagnostics(other, LSPDocumentBase.PUBLISH_DIAGNOSTIC_IDENTIFIER, List.of(ERROR), null);

        assertEquals("no error of a language server that stopped", List.of(), names(other));
    }

    public void testTheSameErrorOfTwoServersIsTwoProblems() throws Exception {
        var project = myFixture.getProject();
        var second = new MockLanguageServerDefinition("second-reporting-server", false);
        LanguageServersRegistry.getInstance().addServerDefinition(project, second,
                List.of(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.foo"), null)));
        try {
            var main = myFixture.configureByText("main.foo", "main");
            var wrappers = LanguageServiceAccessor.getInstance(project).getLanguageServers(main, null, null)
                    .get(1, TimeUnit.HOURS).stream().map(server -> server.getServerWrapper()).toList();
            assertEquals(2, wrappers.size());
            var other = myFixture.addFileToProject("other.foo", "other\nfile").getVirtualFile();

            wrappers.forEach(wrapper -> wrapper.updateDiagnostics(other, LSPDocumentBase.PUBLISH_DIAGNOSTIC_IDENTIFIER,
                    List.of(ERROR), null));
            assertEquals(2, projectErrors(other).size());

            // An empty report of one server takes only its error out
            wrappers.get(0).updateDiagnostics(other, LSPDocumentBase.PUBLISH_DIAGNOSTIC_IDENTIFIER, List.of(), null);
            assertEquals(1, projectErrors(other).size());
        } finally {
            LanguageServersRegistry.getInstance().removeServerDefinition(project, second);
        }
    }

    /**
     * Starts a language server for *.foo files whose client, as it is told of an update of the diagnostics of the given
     * file with an error, does the given interruption, in the update, then holding the lock of the document's cache. The
     * server stays registered until the test ends.
     */
    private LanguageServerWrapper startAServerThatInterruptsAReport(@NotNull String serverId,
                                                                    @NotNull VirtualFile reported,
                                                                    @NotNull BiConsumer<LanguageServerWrapper, VirtualFile> interruption)
            throws Exception {
        var project = myFixture.getProject();
        var interrupted = new AtomicReference<LanguageServerWrapper>();
        var definition = new MockLanguageServerDefinition(serverId, false) {
            @Override
            public @NotNull LSPClientFeatures createClientFeatures() {
                return new LSPClientFeatures().setDiagnosticFeature(new LSPDiagnosticFeature() {
                    @Override
                    public void diagnosticsUpdated(@NotNull VirtualFile file, @NotNull List<Diagnostic> diagnostics) {
                        var wrapper = interrupted.get();
                        if (wrapper != null && file.equals(reported) && !diagnostics.isEmpty()) {
                            interruption.accept(wrapper, file);
                        }
                    }
                });
            }
        };
        LanguageServersRegistry.getInstance().addServerDefinition(project, definition,
                List.of(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.foo"), null)));
        Disposer.register(getTestRootDisposable(),
                () -> LanguageServersRegistry.getInstance().removeServerDefinition(project, definition));
        var main = myFixture.configureByText("main.foo", "main");
        var wrapper = LanguageServiceAccessor.getInstance(project).getLanguageServers(main, null, null)
                .get(1, TimeUnit.HOURS).stream().map(server -> server.getServerWrapper())
                .filter(server -> server.getServerDefinition() == definition).findFirst().orElseThrow();
        interrupted.set(wrapper);
        return wrapper;
    }

    /**
     * Opens a file, which starts the language server, and returns it. The bound only ends a hang.
     */
    private LanguageServerWrapper startTheServer() throws Exception {
        var main = myFixture.configureByText("main.foo", "main");
        return LanguageServiceAccessor.getInstance(myFixture.getProject())
                .getLanguageServers(main, null, null).get(1, TimeUnit.HOURS).get(0).getServerWrapper();
    }

    /**
     * Returns the errors of the given file that LSP4IJ lists in Project Errors.
     */
    private List<FileProblem> projectErrors(@NotNull VirtualFile file) {
        var project = myFixture.getProject();
        assertTrue("the Problems view must be available", LSPProjectErrors.isAvailable());
        var provider = LSPProjectErrorsProvider.getInstance(project);
        return ProblemsCollector.getInstance(project).getFileProblems(file).stream()
                .filter(problem -> problem.getProvider() == provider)
                .map(FileProblem.class::cast)
                .toList();
    }

    /**
     * Returns the errors of the given file that LSP4IJ lists in Project Errors, each as its file, line, column and text.
     */
    private List<String> names(@NotNull VirtualFile file) {
        return projectErrors(file).stream().map(Object::toString).toList();
    }

    private static Diagnostic diagnostic(String message, DiagnosticSeverity severity, int line, int character) {
        var diagnostic = new Diagnostic(new Range(new Position(line, character), new Position(line, character + 1)),
                message, severity, "mock");
        diagnostic.setCode(Either.forLeft("E42"));
        return diagnostic;
    }
}
