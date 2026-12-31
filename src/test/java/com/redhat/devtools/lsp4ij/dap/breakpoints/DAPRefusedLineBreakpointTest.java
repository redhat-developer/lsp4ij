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
package com.redhat.devtools.lsp4ij.dap.breakpoints;

import com.intellij.execution.configurations.ConfigurationType;
import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.execution.process.ProcessHandler;
import com.intellij.execution.runners.ExecutionEnvironmentBuilder;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.fileTypes.PlainTextFileType;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.io.NioFiles;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.HeavyPlatformTestCase;
import com.intellij.xdebugger.XDebugSession;
import com.intellij.xdebugger.XDebuggerManager;
import com.intellij.xdebugger.breakpoints.XLineBreakpoint;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfigurationOptions;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptor;
import org.eclipse.lsp4j.debug.Breakpoint;
import org.eclipse.lsp4j.debug.Capabilities;
import org.eclipse.lsp4j.debug.SetBreakpointsArguments;
import org.eclipse.lsp4j.debug.SetBreakpointsResponse;
import org.eclipse.lsp4j.debug.services.IDebugProtocolServer;
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode;
import org.jetbrains.annotations.NotNull;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * A debug adapter which refuses the 'setBreakpoints' request of a line breakpoint that is added or changed during the
 * session: the breakpoints of the file are shown as invalid, with its message (#3029).
 */
public class DAPRefusedLineBreakpointTest extends HeavyPlatformTestCase {

    // What the session was asked to show, in this order
    private final List<String> shown = new CopyOnWriteArrayList<>();
    private Path dir;
    private BreakpointHandlerBase<XLineBreakpoint<?>> handler;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        dir = Files.createTempDirectory("dap-refused-breakpoints-");
        handler = handler();
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            handler.dispose();
            NioFiles.deleteRecursively(dir);
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testTheBreakpointsOfTheFileShowTheMessageUntilTheDebugAdapterTakesThem() throws Exception {
        var server = new Server();
        handler.initialize(server.proxy, new Capabilities()).join();
        handler.registerBreakpoint(breakpoint("a.lua", 0));
        server.verify(0);
        handler.registerBreakpoint(breakpoint("other.lua", 0));
        // The breakpoints of each file are sent again: the last request of each one is answered
        server.verifyAllUnanswered();
        shown.clear();

        var second = breakpoint("a.lua", 1);
        handler.registerBreakpoint(second);
        server.answerUnanswered("a.lua", false);
        server.answerUnanswered("other.lua", true);

        assertEquals(List.of("a.lua:1 invalid: No code at a.lua", "a.lua:2 invalid: No code at a.lua",
                "other.lua:1 verified"), shown.stream().sorted().toList());
        shown.clear();

        handler.unregisterBreakpoint(second, false);
        server.verifyAllUnanswered();
        assertTrue(shown.toString(), shown.contains("a.lua:1 verified"));
    }

    public void testALateRefusalOfAnOlderRequestChangesNothing() throws Exception {
        var server = new Server();
        handler.initialize(server.proxy, new Capabilities()).join();
        handler.registerBreakpoint(breakpoint("a.lua", 0));
        handler.registerBreakpoint(breakpoint("a.lua", 1));
        server.verify(1);
        assertEquals(List.of("a.lua:1 verified", "a.lua:2 verified"), shown);

        server.refuse(0);

        assertEquals(List.of("a.lua:1 verified", "a.lua:2 verified"), shown);
    }

    public void testABreakpointWhichAnotherSessionBoundStaysVerified() throws Exception {
        var first = new Server();
        var second = new Server();
        handler.initialize(first.proxy, new Capabilities()).join();
        handler.initialize(second.proxy, new Capabilities()).join();
        handler.registerBreakpoint(breakpoint("a.lua", 0));

        first.verify(0);
        second.refuse(0);

        assertFalse(shown.toString(), shown.stream().anyMatch(text -> text.contains("invalid")));
    }

    public void testARefusedStartStillFails() throws Exception {
        var server = new Server();
        handler.registerBreakpoint(breakpoint("a.lua", 0));
        var sent = handler.initialize(server.proxy, new Capabilities());

        server.refuse(0);

        assertTrue(sent.isCompletedExceptionally());
        assertEquals(List.of("a.lua:1 invalid: No code at a.lua"), shown);
    }

    private XDebugSession session() {
        return (XDebugSession) Proxy.newProxyInstance(XDebugSession.class.getClassLoader(),
                new Class<?>[]{XDebugSession.class}, (proxy, method, args) -> {
                    String state = switch (method.getName()) {
                        case "setBreakpointVerified" -> " verified";
                        case "setBreakpointInvalid" -> " invalid: " + args[1];
                        default -> null;
                    };
                    if (state != null) {
                        var breakpoint = (XLineBreakpoint<?>) args[0];
                        shown.add(Path.of(VfsUtilCore.urlToPath(breakpoint.getFileUrl())).getFileName() + ":"
                                + (breakpoint.getLine() + 1) + state);
                    }
                    return null;
                });
    }

    private @NotNull XLineBreakpoint<?> breakpoint(@NotNull String fileName, int line) throws Exception {
        var path = dir.resolve(fileName);
        if (!Files.exists(path)) {
            Files.writeString(path, "local a = 1\nlocal b = 2\n");
        }
        var file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path);
        assertNotNull(file);
        return WriteAction.compute(() -> XDebuggerManager.getInstance(getProject()).getBreakpointManager()
                .addLineBreakpoint(new DAPBreakpointType(), file.getUrl(), line, new DAPBreakpointProperties()));
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private @NotNull BreakpointHandlerBase<XLineBreakpoint<?>> handler() throws Exception {
        var type = Arrays.stream(ConfigurationType.CONFIGURATION_TYPE_EP.getExtensions())
                .filter(t -> t.getId().equals("DAPConfiguration")).findFirst().orElseThrow();
        var configuration = type.getConfigurationFactories()[0].createTemplateConfiguration(getProject());
        var environment = ExecutionEnvironmentBuilder.create(getProject(),
                DefaultDebugExecutor.getDebugExecutorInstance(), configuration).build();
        var descriptor = new DebugAdapterDescriptor(new DAPRunConfigurationOptions(), environment, null) {
            @Override
            public @NotNull ProcessHandler startServer() {
                throw new UnsupportedOperationException();
            }

            @Override
            public @NotNull String getId() {
                return "refused-breakpoints";
            }

            @Override
            public @NotNull Map<String, Object> getDapParameters() {
                return Map.of();
            }

            @Override
            public @NotNull FileType getFileType() {
                return PlainTextFileType.INSTANCE;
            }

            @Override
            public boolean isDebuggableFile(@NotNull VirtualFile file, @NotNull Project project) {
                return true;
            }
        };
        return (BreakpointHandlerBase) new DAPBreakpointHandlerBase<>(DAPBreakpointType.class, session(), descriptor,
                getProject()) {
        };
    }

    /**
     * A debug adapter which answers a 'setBreakpoints' request when the test says so.
     */
    private static final class Server {

        private final List<SetBreakpointsArguments> requests = new CopyOnWriteArrayList<>();
        private final List<CompletableFuture<SetBreakpointsResponse>> answers = new CopyOnWriteArrayList<>();
        private final IDebugProtocolServer proxy = (IDebugProtocolServer) Proxy.newProxyInstance(
                IDebugProtocolServer.class.getClassLoader(), new Class<?>[]{IDebugProtocolServer.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "setBreakpoints" -> {
                        var answer = new CompletableFuture<SetBreakpointsResponse>();
                        requests.add((SetBreakpointsArguments) args[0]);
                        answers.add(answer);
                        yield answer;
                    }
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    default -> throw new AssertionError(method.getName());
                });

        void verify(int request) {
            var response = new SetBreakpointsResponse();
            response.setBreakpoints(Arrays.stream(requests.get(request).getBreakpoints())
                    .map(source -> {
                        var breakpoint = new Breakpoint();
                        breakpoint.setLine(source.getLine());
                        breakpoint.setVerified(true);
                        return breakpoint;
                    })
                    .toArray(Breakpoint[]::new));
            answers.get(request).complete(response);
        }

        void refuse(int request) {
            // The short form of the error, and the message for the user
            var body = Map.of("error", Map.of("id", 1.0, "format", "No code at {file}",
                    "variables", Map.of("file", requests.get(request).getSource().getName())));
            answers.get(request).completeExceptionally(new ResponseErrorException(
                    new ResponseError(ResponseErrorCode.UnknownErrorCode, "no_code", body)));
        }

        void answerUnanswered(@NotNull String fileName, boolean verified) {
            for (int i = 0; i < requests.size(); i++) {
                if (!answers.get(i).isDone() && fileName.equals(requests.get(i).getSource().getName())) {
                    if (verified) {
                        verify(i);
                    } else {
                        refuse(i);
                    }
                }
            }
        }

        void verifyAllUnanswered() {
            for (int i = 0; i < requests.size(); i++) {
                if (!answers.get(i).isDone()) {
                    verify(i);
                }
            }
        }
    }
}
