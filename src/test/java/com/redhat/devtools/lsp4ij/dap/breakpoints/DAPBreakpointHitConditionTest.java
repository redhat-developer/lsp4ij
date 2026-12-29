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
import com.intellij.icons.AllIcons;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.fileTypes.PlainTextFileType;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.HeavyPlatformTestCase;
import com.intellij.ui.components.JBTextField;
import com.intellij.util.ui.UIUtil;
import com.intellij.util.xmlb.XmlSerializer;
import com.intellij.xdebugger.XDebugSession;
import com.intellij.xdebugger.XDebuggerManager;
import com.intellij.xdebugger.breakpoints.XBreakpoint;
import com.intellij.xdebugger.breakpoints.XBreakpointListener;
import com.intellij.xdebugger.breakpoints.XLineBreakpoint;
import com.intellij.xdebugger.impl.breakpoints.XExpressionImpl;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfigurationOptions;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptor;
import org.eclipse.lsp4j.debug.Breakpoint;
import org.eclipse.lsp4j.debug.Capabilities;
import org.eclipse.lsp4j.debug.SetBreakpointsArguments;
import org.eclipse.lsp4j.debug.SetBreakpointsResponse;
import org.eclipse.lsp4j.debug.SourceBreakpoint;
import org.eclipse.lsp4j.debug.services.IDebugProtocolServer;
import org.jetbrains.annotations.NotNull;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * A DAP line breakpoint has a hit condition, which it keeps with the project, which its properties panel changes, and
 * which is sent to the DAP server with the breakpoint.
 */
public class DAPBreakpointHitConditionTest extends HeavyPlatformTestCase {

    // The message which each line of the handler of conditional() shows, or null for none, and what it prints
    private final Map<Integer, String> shown = new HashMap<>();
    private final List<String> printed = new ArrayList<>();
    private DAPBreakpointHandlerBase<XLineBreakpoint<DAPBreakpointProperties>> handler;
    private Path directory;

    @Override
    protected void tearDown() throws Exception {
        try {
            if (handler != null) {
                handler.dispose();
                FileUtil.delete(directory.toFile());
            }
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testTheHitConditionIsSent() throws Exception {
        var dir = Files.createTempDirectory("dap-hit-conditions-");
        var everyTime = breakpoint(dir.resolve("a.lua"), 0);
        var fromTheThirdHit = breakpoint(dir.resolve("a.lua"), 1);
        var blank = breakpoint(dir.resolve("a.lua"), 2);
        fromTheThirdHit.getProperties().setHitCondition(">= 3");
        blank.getProperties().setHitCondition(" ");

        var requests = new ArrayList<SetBreakpointsArguments>();
        var handler = handler();
        try {
            for (var breakpoint : List.of(everyTime, fromTheThirdHit, blank)) {
                handler.registerBreakpoint(breakpoint);
            }
            handler.initialize(server(requests), new Capabilities()).join();

            assertEquals(1, requests.size());
            var sent = Arrays.stream(requests.get(0).getBreakpoints()).map(SourceBreakpoint::getHitCondition).toList();
            assertEquals(Arrays.asList(null, ">= 3", null), sent);
        } finally {
            handler.dispose();
            FileUtil.delete(dir.toFile());
        }
    }

    public void testABreakpointSaysWhichConditionsTheDebugAdapterMayIgnore() throws Exception {
        String condition = DAPBundle.message("dap.breakpoints.condition.unsupported");
        String hitCondition = DAPBundle.message("dap.breakpoints.hit.condition.unsupported");
        String both = DAPBundle.message("dap.breakpoints.conditions.unsupported");

        // Without a condition, with one, with a hit condition, and with both
        assertPresentations(new Capabilities(), null, condition, hitCondition, both);

        var conditions = new Capabilities();
        conditions.setSupportsConditionalBreakpoints(true);
        assertPresentations(conditions, null, null, hitCondition, hitCondition);

        var hitConditions = new Capabilities();
        hitConditions.setSupportsConditionalBreakpoints(true);
        hitConditions.setSupportsHitConditionalBreakpoints(true);
        assertPresentations(hitConditions, null, null, null, null);
    }

    /**
     * Has a debug adapter with the given capabilities bind four breakpoints, without a condition, with one, with a hit
     * condition and with both, and checks that each shows as verified with the given message, or without one.
     */
    private void assertPresentations(@NotNull Capabilities capabilities, String... messages) throws Exception {
        var dir = Files.createTempDirectory("dap-hit-conditions-");
        var shown = new HashMap<Integer, String>();
        var session = (XDebugSession) Proxy.newProxyInstance(XDebugSession.class.getClassLoader(),
                new Class<?>[]{XDebugSession.class}, (proxy, method, args) -> {
                    if (method.getName().equals("setBreakpointVerified")) {
                        shown.put(((XLineBreakpoint<?>) args[0]).getLine(), null);
                    } else if (method.getName().equals("updateBreakpointPresentation")) {
                        assertSame("the program stops at it", AllIcons.Debugger.Db_verified_breakpoint, args[1]);
                        shown.put(((XLineBreakpoint<?>) args[0]).getLine(), (String) args[2]);
                    }
                    return null;
                });
        var handler = handler(session);
        try {
            for (int line = 0; line < messages.length; line++) {
                var breakpoint = breakpoint(dir.resolve("a.lua"), line);
                if (line == 1 || line == 3) {
                    breakpoint.setConditionExpression(XExpressionImpl.fromText("a == 1"));
                }
                breakpoint.getProperties().setHitCondition(line >= 2 ? "3" : "");
                handler.registerBreakpoint(breakpoint);
            }
            handler.initialize(server(new ArrayList<>()), capabilities).join();

            for (int line = 0; line < messages.length; line++) {
                assertTrue("line " + line, shown.containsKey(line));
                assertEquals("line " + line, messages[line], shown.get(line));
            }
        } finally {
            handler.dispose();
            FileUtil.delete(dir.toFile());
        }
    }

    public void testTheConsoleSaysItOncePerBreakpoint() throws Exception {
        var first = conditional(0);
        var second = conditional(1);
        var server = server(new ArrayList<>());
        handler.registerBreakpoint(first);
        handler.initialize(server, new Capabilities()).join();
        // Which sends both
        handler.registerBreakpoint(second);

        String message = DAPBundle.message("dap.breakpoints.hit.condition.unsupported");
        assertEquals(List.of(DAPBundle.message("dap.breakpoints.condition.console", "a.lua:1", message),
                DAPBundle.message("dap.breakpoints.condition.console", "a.lua:2", message)), printed);
    }

    public void testTheMessageIsAboutTheSessionsWhichBoundTheBreakpoint() throws Exception {
        String message = DAPBundle.message("dap.breakpoints.hit.condition.unsupported");
        var supported = new Capabilities();
        supported.setSupportsHitConditionalBreakpoints(true);
        var breakpoint = conditional(0);
        handler.registerBreakpoint(breakpoint);
        var worker = server(new ArrayList<>());
        var root = server(new ArrayList<>());
        handler.initialize(worker, supported).join();
        handler.initialize(root, new Capabilities()).join();
        assertEquals("One of them may ignore it", message, shown.get(0));

        // The root session doesn't own the target: that it doesn't support the condition is no matter
        var unbound = new Breakpoint();
        unbound.setVerified(false);
        handler.updateBreakpoint(root, unbound, breakpoint);
        assertNull(shown.get(0));

        // And one which bound it, and ends
        var bound = new Breakpoint();
        bound.setVerified(true);
        handler.updateBreakpoint(root, bound, breakpoint);
        assertEquals(message, shown.get(0));
        handler.forgetSession(root);
        assertNull(shown.get(0));
    }

    public void testTheMessageGoesOnceTheDebugAdapterAnnouncesTheSupport() throws Exception {
        var capabilities = new Capabilities();
        var breakpoint = conditional(0);
        handler.registerBreakpoint(breakpoint);
        var server = server(new ArrayList<>());
        handler.initialize(server, () -> capabilities).join();
        assertEquals(DAPBundle.message("dap.breakpoints.hit.condition.unsupported"), shown.get(0));

        // As a 'capabilities' event says
        capabilities.setSupportsHitConditionalBreakpoints(true);
        handler.showConditionSupport(server);

        assertTrue(shown.containsKey(0));
        assertNull(shown.get(0));
    }

    /**
     * Returns a breakpoint with a hit condition at the given line, in the file of {@link #handler}.
     */
    private XLineBreakpoint<DAPBreakpointProperties> conditional(int line) throws Exception {
        if (handler == null) {
            directory = Files.createTempDirectory("dap-hit-conditions-");
            handler = handler((XDebugSession) Proxy.newProxyInstance(XDebugSession.class.getClassLoader(),
                    new Class<?>[]{XDebugSession.class}, (proxy, method, args) -> {
                        if (method.getName().equals("setBreakpointVerified")) {
                            shown.put(((XLineBreakpoint<?>) args[0]).getLine(), null);
                        } else if (method.getName().equals("updateBreakpointPresentation")) {
                            shown.put(((XLineBreakpoint<?>) args[0]).getLine(), (String) args[2]);
                        }
                        return null;
                    }));
        }
        var breakpoint = breakpoint(directory.resolve("a.lua"), line);
        breakpoint.getProperties().setHitCondition("3");
        return breakpoint;
    }

    public void testThePropertiesAreSavedAndLoaded() {
        var properties = new DAPBreakpointProperties();
        properties.setHitCondition("% 2");

        var loaded = new DAPBreakpointProperties();
        loaded.loadState(XmlSerializer.deserialize(XmlSerializer.serialize(properties.getState()), DAPBreakpointProperties.class));

        assertEquals("% 2", loaded.getHitCondition());
    }

    public void testThePanelChangesTheHitCondition() throws Exception {
        var dir = Files.createTempDirectory("dap-hit-conditions-");
        var breakpoint = breakpoint(dir.resolve("a.lua"), 0);
        var changed = new ArrayList<XBreakpoint<?>>();
        getProject().getMessageBus().connect(getTestRootDisposable()).subscribe(XBreakpointListener.TOPIC, new XBreakpointListener<>() {
            @Override
            public void breakpointChanged(@NotNull XBreakpoint<?> changedBreakpoint) {
                changed.add(changedBreakpoint);
            }
        });

        var panel = new DAPBreakpointType().createCustomPropertiesPanel(getProject());
        try {
            panel.loadFrom(breakpoint);
            var hitCondition = UIUtil.findComponentOfType(panel.getComponent(), JBTextField.class);
            assertNotNull(hitCondition);
            assertEquals("", hitCondition.getText());

            // nothing changed: the debug sessions are not told
            panel.saveTo(breakpoint);
            assertEmpty(changed);

            hitCondition.setText(" >= 3 ");
            panel.saveTo(breakpoint);
            assertEquals(">= 3", breakpoint.getProperties().getHitCondition());
            assertEquals(List.of(breakpoint), changed);

            hitCondition.setText("");
            panel.saveTo(breakpoint);
            assertEquals("", breakpoint.getProperties().getHitCondition());
            assertEquals(List.of(breakpoint, breakpoint), changed);
        } finally {
            panel.dispose();
            FileUtil.delete(dir.toFile());
        }
    }

    private DAPBreakpointHandlerBase<XLineBreakpoint<DAPBreakpointProperties>> handler() throws Exception {
        return handler((XDebugSession) Proxy.newProxyInstance(XDebugSession.class.getClassLoader(),
                new Class<?>[]{XDebugSession.class}, (p, m, a) -> null));
    }

    private DAPBreakpointHandlerBase<XLineBreakpoint<DAPBreakpointProperties>> handler(@NotNull XDebugSession session)
            throws Exception {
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
                return "hit-conditions";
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
        return new DAPBreakpointHandlerBase<>(DAPBreakpointType.class, session, descriptor, getProject()) {
            @Override
            void printWarning(@NotNull String message) {
                printed.add(message);
            }
        };
    }

    private static IDebugProtocolServer server(List<SetBreakpointsArguments> requests) {
        return (IDebugProtocolServer) Proxy.newProxyInstance(IDebugProtocolServer.class.getClassLoader(), new Class<?>[]{IDebugProtocolServer.class}, (p, m, a) -> {
            if (m.getName().equals("setBreakpoints")) {
                var request = (SetBreakpointsArguments) a[0];
                requests.add(request);
                var response = new SetBreakpointsResponse();
                response.setBreakpoints(Arrays.stream(request.getBreakpoints()).map(sent -> {
                    var bound = new Breakpoint();
                    bound.setVerified(true);
                    return bound;
                }).toArray(Breakpoint[]::new));
                return CompletableFuture.completedFuture(response);
            }
            if (m.getName().equals("equals")) return p == a[0];
            if (m.getName().equals("hashCode")) return System.identityHashCode(p);
            throw new AssertionError(m.getName());
        });
    }

    private XLineBreakpoint<DAPBreakpointProperties> breakpoint(Path path, int line) throws Exception {
        if (!Files.exists(path)) {
            Files.writeString(path, "local a = 1\nlocal b = 2\nlocal c = 3\nlocal d = 4\n");
        }
        var file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path);
        assertNotNull(file);
        return WriteAction.compute(() -> XDebuggerManager.getInstance(getProject()).getBreakpointManager()
                .addLineBreakpoint(new DAPBreakpointType(), file.getUrl(), line, new DAPBreakpointProperties()));
    }
}
