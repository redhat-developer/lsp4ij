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
package com.redhat.devtools.lsp4ij.dap.breakpoints;

import com.intellij.execution.configurations.ConfigurationType;
import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.execution.process.ProcessHandler;
import com.intellij.execution.runners.ExecutionEnvironmentBuilder;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.fileTypes.PlainTextFileType;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.util.TextRange;
import com.intellij.testFramework.HeavyPlatformTestCase;
import com.intellij.util.xmlb.XmlSerializer;
import com.intellij.xdebugger.XDebugSession;
import com.intellij.xdebugger.XDebuggerManager;
import com.intellij.xdebugger.breakpoints.XLineBreakpoint;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfigurationOptions;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptor;
import org.eclipse.lsp4j.debug.Breakpoint;
import org.eclipse.lsp4j.debug.BreakpointLocation;
import org.eclipse.lsp4j.debug.Capabilities;
import org.eclipse.lsp4j.debug.SetBreakpointsArguments;
import org.eclipse.lsp4j.debug.SetBreakpointsResponse;
import org.eclipse.lsp4j.debug.Source;
import org.eclipse.lsp4j.debug.StackFrame;
import org.eclipse.lsp4j.debug.services.IDebugProtocolServer;
import org.jetbrains.annotations.NotNull;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/**
 * A DAP line breakpoint has a hit condition, which it keeps with the project, which its properties panel changes, and
 * which is sent to the DAP server with the breakpoint.
 */
/**
 * A DAP breakpoint on one location of its line, as the 'breakpointLocations' request gives them (#2110): its column is
 * sent and kept, a stop at that column is at it, and the locations of a line give the ranges of its variants.
 */
public class DAPBreakpointColumnTest extends HeavyPlatformTestCase {

    public void testTheColumnOfABreakpointOnALocationIsSent() throws Exception {
        var dir = Files.createTempDirectory("dap-breakpoint-columns-");
        var bar = breakpoint(dir.resolve("a.js"), 0, 11);
        var baz = breakpoint(dir.resolve("a.js"), 0, 23);
        var line = breakpoint(dir.resolve("a.js"), 1, 0);
        var requests = new ArrayList<SetBreakpointsArguments>();
        var handler = handler();
        try {
            for (var breakpoint : List.of(bar, baz, line)) {
                handler.registerBreakpoint(breakpoint);
            }
            handler.initialize(server(requests), new Capabilities()).join();

            assertEquals(1, requests.size());
            var sent = Arrays.stream(requests.get(0).getBreakpoints())
                    .map(breakpoint -> breakpoint.getLine() + ":" + breakpoint.getColumn())
                    .sorted()
                    .toList();
            assertEquals("a breakpoint on the whole line has no column", List.of("1:11", "1:23", "2:null"), sent);
        } finally {
            handler.dispose();
            FileUtil.delete(dir.toFile());
        }
    }

    public void testAStopIsAtTheBreakpointOfItsColumn() throws Exception {
        assertAStopIsAtTheBreakpointOfItsColumn(false);
    }

    /**
     * A DAP server which reports the line of each breakpoint, as most do, installs the breakpoints on that line: the
     * stop is still at the breakpoint of its column.
     */
    public void testAStopIsAtTheBreakpointOfItsColumnWhenTheDAPServerReportsTheirLine() throws Exception {
        assertAStopIsAtTheBreakpointOfItsColumn(true);
    }

    /**
     * A breakpoint on the whole line, as a logpoint which doesn't suspend, comes before a breakpoint on a location of
     * the line: a stop at that location is still at the breakpoint of its column, and a stop elsewhere on the line is at
     * the breakpoint on the whole line.
     */
    public void testAStopIsAtTheBreakpointOfItsColumnBeforeOneOnTheWholeLine() throws Exception {
        var dir = Files.createTempDirectory("dap-breakpoint-columns-");
        var path = dir.resolve("a.js");
        var line = breakpoint(path, 0, 0);
        var baz = breakpoint(path, 0, 23);
        var handler = handler();
        try {
            handler.registerBreakpoint(line);
            handler.registerBreakpoint(baz);
            var server = server(new ArrayList<>(), true);
            handler.initialize(server, new Capabilities()).join();

            var file = Objects.requireNonNull(line.getSourcePosition()).getFile().toNioPath();
            assertSame(baz, handler.findBreakpoint(server, frame(file, 1, 23)));
            assertSame(line, handler.findBreakpoint(server, frame(file, 1, 11)));
        } finally {
            handler.dispose();
            FileUtil.delete(dir.toFile());
        }
    }

    private void assertAStopIsAtTheBreakpointOfItsColumn(boolean withLines) throws Exception {
        var dir = Files.createTempDirectory("dap-breakpoint-columns-");
        var path = dir.resolve("a.js");
        var bar = breakpoint(path, 0, 11);
        var baz = breakpoint(path, 0, 23);
        var handler = handler();
        try {
            handler.registerBreakpoint(bar);
            handler.registerBreakpoint(baz);
            var server = server(new ArrayList<>(), withLines);
            handler.initialize(server, new Capabilities()).join();

            // The path of the file as the DAP server gives it: on Windows, not the short name that the temporary
            // directory may have
            var file = Objects.requireNonNull(bar.getSourcePosition()).getFile().toNioPath();
            assertSame(baz, handler.findBreakpoint(server, frame(file, 1, 23)));
            assertSame(bar, handler.findBreakpoint(server, frame(file, 1, 11)));
            assertNotNull("a stop at another column of the line is at one of its breakpoints",
                    handler.findBreakpoint(server, frame(file, 1, 1)));
        } finally {
            handler.dispose();
            FileUtil.delete(dir.toFile());
        }
    }

    public void testThePropertiesAreSavedAndLoaded() {
        var properties = properties(11, 16);

        var loaded = new DAPBreakpointProperties();
        loaded.loadState(XmlSerializer.deserialize(XmlSerializer.serialize(properties.getState()), DAPBreakpointProperties.class));

        assertEquals(11, loaded.getColumn());
        assertEquals(16, loaded.getEndColumn());
        assertEquals("a breakpoint of an earlier version is on the whole line", 0, new DAPBreakpointProperties().getColumn());
    }

    public void testTheLocationsOfALineGiveTheRangesOfItsVariants() {
        // Line 3, at offset 100 of the document. The emoji is a surrogate pair, two UTF-16 code units, as DAP columns
        // and document offsets count it: "b()" is at column 13, and "c" at column 18, of the 20 units of the line
        String line = "a(\uD83D\uDE00, () => b(), c);";
        var ranges = DAPBreakpointLocationRange.of(new BreakpointLocation[]{
                location(3, 18, null),
                location(3, 1, 30),
                location(3, 13, 16),
                location(3, 13, null),
                location(3, 99, null),
                location(4, 2, null)
        }, 3, 100, line);

        assertEquals("in the order of their columns, once each, without those outside the line",
                List.of(1, 13, 18), ranges.stream().map(DAPBreakpointLocationRange::column).toList());
        assertEquals("to the end column, or to the end of the line",
                List.of(new TextRange(100, 120), new TextRange(112, 115), new TextRange(117, 120)),
                ranges.stream().map(DAPBreakpointLocationRange::range).toList());
        assertEquals(List.of(line, "b()", "c);"), ranges.stream().map(DAPBreakpointLocationRange::text).toList());
        assertEquals(List.of(30, 16, 0), ranges.stream().map(DAPBreakpointLocationRange::endColumn).toList());

        assertEmpty("one location is the whole line", DAPBreakpointLocationRange.of(
                new BreakpointLocation[]{location(3, 5, null)}, 3, 100, line));
    }

    private DAPBreakpointHandlerBase<XLineBreakpoint<DAPBreakpointProperties>> handler() throws Exception {
        var type = Arrays.stream(ConfigurationType.CONFIGURATION_TYPE_EP.getExtensions())
                .filter(t -> t.getId().equals("DAPConfiguration")).findFirst().orElseThrow();
        var config = type.getConfigurationFactories()[0].createTemplateConfiguration(getProject());
        var environment = ExecutionEnvironmentBuilder.create(getProject(), DefaultDebugExecutor.getDebugExecutorInstance(), config).build();
        var descriptor = new DebugAdapterDescriptor(new DAPRunConfigurationOptions(), environment, null) {
            @Override
            public ProcessHandler startServer() {
                throw new UnsupportedOperationException();
            }

            @Override
            public String getId() {
                return "breakpoint-columns";
            }

            @Override
            public Map<String, Object> getDapParameters() {
                return Map.of();
            }

            @Override
            public FileType getFileType() {
                return PlainTextFileType.INSTANCE;
            }

            @Override
            public boolean isDebuggableFile(VirtualFile file, Project project) {
                return true;
            }
        };
        var session = (XDebugSession) Proxy.newProxyInstance(XDebugSession.class.getClassLoader(), new Class<?>[]{XDebugSession.class}, (p, m, a) -> null);
        return new DAPBreakpointHandlerBase<>(DAPBreakpointType.class, session, descriptor, getProject()) {
        };
    }

    private static IDebugProtocolServer server(List<SetBreakpointsArguments> requests) {
        return server(requests, false);
    }

    /**
     * Returns a DAP server which answers a breakpoint per source breakpoint, in the same order, with the line of the
     * source breakpoint if withLines is true, and without a line of its own otherwise.
     */
    private static IDebugProtocolServer server(List<SetBreakpointsArguments> requests, boolean withLines) {
        return (IDebugProtocolServer) Proxy.newProxyInstance(IDebugProtocolServer.class.getClassLoader(), new Class<?>[]{IDebugProtocolServer.class}, (p, m, a) -> {
            if (m.getName().equals("setBreakpoints")) {
                var arguments = (SetBreakpointsArguments) a[0];
                requests.add(arguments);
                var response = new SetBreakpointsResponse();
                response.setBreakpoints(Arrays.stream(arguments.getBreakpoints()).map(sourceBreakpoint -> {
                    var breakpoint = new Breakpoint();
                    breakpoint.setVerified(true);
                    if (withLines) {
                        breakpoint.setLine(sourceBreakpoint.getLine());
                    }
                    return breakpoint;
                }).toArray(Breakpoint[]::new));
                return CompletableFuture.completedFuture(response);
            }
            if (m.getName().equals("equals")) return p == a[0];
            if (m.getName().equals("hashCode")) return System.identityHashCode(p);
            throw new AssertionError(m.getName());
        });
    }

    private XLineBreakpoint<DAPBreakpointProperties> breakpoint(Path path, int line, int column) throws Exception {
        if (!Files.exists(path)) {
            Files.writeString(path, "foo(() => bar(), x => baz(x));\nqux();\n");
        }
        var file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path);
        assertNotNull(file);
        return WriteAction.compute(() -> XDebuggerManager.getInstance(getProject()).getBreakpointManager()
                .addLineBreakpoint(new DAPBreakpointType(), file.getUrl(), line, properties(column, 0)));
    }

    private static DAPBreakpointProperties properties(int column, int endColumn) {
        var properties = new DAPBreakpointProperties();
        properties.setColumn(column);
        properties.setEndColumn(endColumn);
        return properties;
    }

    private static StackFrame frame(Path path, int line, int column) {
        var source = new Source();
        source.setPath(path.toString());
        var frame = new StackFrame();
        frame.setSource(source);
        frame.setLine(line);
        frame.setColumn(column);
        return frame;
    }

    private static BreakpointLocation location(int line, int column, Integer endColumn) {
        var location = new BreakpointLocation();
        location.setLine(line);
        location.setColumn(column);
        location.setEndColumn(endColumn);
        return location;
    }
}
