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
package com.redhat.devtools.lsp4ij.dap.memory;

import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.TestActionEvent;
import com.intellij.xdebugger.frame.XFullValueEvaluator.XFullValueEvaluationCallback;
import com.intellij.xdebugger.impl.actions.XDebuggerActions;
import com.intellij.xdebugger.impl.ui.tree.XDebuggerTree;
import com.intellij.xdebugger.impl.ui.tree.nodes.XValueNodeImpl;
import com.redhat.devtools.lsp4ij.dap.DAPDebuggerEditorsProvider;
import com.redhat.devtools.lsp4ij.dap.client.variables.DAPValue;
import org.jetbrains.annotations.NotNull;

import java.lang.reflect.Proxy;
import java.math.BigInteger;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static com.redhat.devtools.lsp4ij.dap.memory.MemoryServer.BUF_REFERENCE;
import static com.redhat.devtools.lsp4ij.dap.memory.MemoryServer.END_REFERENCE;

/**
 * "View Memory" opens the Memory view of a value with a memory reference, which shows the bytes around it, a page of
 * 4 KiB read at a time as it shows them, and the unreadable ones as ?? (#2112).
 */
public class DAPMemoryViewSessionTest extends DAPMemorySessionTestCase {

    public void testViewMemoryShowsForAValueWithAMemoryReference() throws Exception {
        debug(true, true);

        assertTrue("buf has a memory reference", viewMemory(variable("buf")).getPresentation().isEnabledAndVisible());
        assertFalse("len has none", viewMemory(variable("len")).getPresentation().isEnabledAndVisible());
        assertTrue("an evaluated expression", viewMemory(evaluate("buf")).getPresentation().isEnabledAndVisible());
    }

    public void testViewMemoryIsHiddenWhenTheDebugAdapterDoesNotReadMemory() throws Exception {
        debug(false, false);

        assertFalse(viewMemory(variable("buf")).getPresentation().isEnabledAndVisible());
    }

    public void testViewMemoryOfALazyVariableShowsOnceItsValueIsShown() throws Exception {
        debug(true, true);
        server.lazyBuf();
        var lazyBuf = variable("lazyBuf");
        assertFalse("a lazy variable has no memory reference until its value is shown",
                viewMemory(lazyBuf).getPresentation().isEnabledAndVisible());

        showValue(lazyBuf);

        var event = viewMemory(lazyBuf);
        assertTrue("its value has the memory reference of buf", event.getPresentation().isEnabledAndVisible());
        ActionManager.getInstance().getAction("DAP.ViewMemory").actionPerformed(event);
        assertTrue(Arrays.stream(FileEditorManager.getInstance(getProject()).getOpenFiles())
                .anyMatch(file -> file instanceof DAPMemoryFile memory && BUF_REFERENCE.equals(memory.getMemoryReference())));
    }

    public void testViewMemoryOpensOneTabPerMemoryReference() throws Exception {
        debug(true, true);
        var action = ActionManager.getInstance().getAction("DAP.ViewMemory");

        action.actionPerformed(viewMemory(variable("buf")));
        action.actionPerformed(viewMemory(variable("buf")));

        var files = Arrays.stream(FileEditorManager.getInstance(getProject()).getOpenFiles())
                .filter(DAPMemoryFile.class::isInstance)
                .map(DAPMemoryFile.class::cast)
                .toList();
        assertSize(1, files);
        assertEquals(BUF_REFERENCE, files.get(0).getMemoryReference());
        assertEquals("buf · " + BUF_REFERENCE, files.get(0).getName());
    }

    public void testTheViewShowsTheBytesAroundTheMemoryReference() throws Exception {
        debug(true, true);
        var model = openView(BUF_REFERENCE).getModel();
        int row = model.getReferenceRow();

        assertEquals(List.of(
                        "00007FFEEFBFF590  0D 00 00 00 00 00 00 00  A0 F5 BF EF FE 7F 00 00  ................",
                        "00007FFEEFBFF5A0  48 65 6C 6C 6F 2C 20 77  6F 72 6C 64 21 00 00 00  Hello, world!...",
                        "00007FFEEFBFF5B0  00 00 00 00 00 00 00 00  00 00 00 00 00 00 00 00  ................"),
                rows(model, row - 1, row + 1));
    }

    public void testThePagesAreReadAsTheViewShowsThem() throws Exception {
        debug(true, true);
        var model = openView(BUF_REFERENCE).getModel();
        int row = model.getReferenceRow();

        // The row before that of buf is in the page before its own
        rows(model, row - 1, row + 1);

        assertEquals(List.of(BUF_REFERENCE + " 0 4096", BUF_REFERENCE + " -4096 4096"), server.getReads().stream()
                .map(read -> read.getMemoryReference() + " " + read.getOffset() + " " + read.getCount())
                .toList());
    }

    public void testTheBytesPastTheReadableMemoryAreUnreadable() throws Exception {
        debug(true, true);
        var model = openView(END_REFERENCE).getModel();
        int row = model.getReferenceRow();

        assertEquals(List.of(
                        "00007FFEEFBFFFF0  00 00 00 00 00 00 00 00  00 00 00 00 00 00 00 00  ................",
                        "00007FFEEFC00000  ?? ?? ?? ?? ?? ?? ?? ??  ?? ?? ?? ?? ?? ?? ?? ??  ????????????????"),
                rows(model, row - 1, row));
    }

    public void testTheBytesBeforeAnAddressOfZeroShowTheirOffset() throws Exception {
        debug(true, true);
        // As vscode-js-debug numbers the bytes of a buffer from 0
        var model = openView(MemoryServer.reference(MemoryServer.BASE)).getModel();
        model.setReferenceAddress(BigInteger.ZERO);
        int row = model.getReferenceRow();

        assertTrue(model.getRowText(row - 1), model.getRowText(row - 1).startsWith("-0x0010 "));
        assertTrue(model.getRowText(row), model.getRowText(row).startsWith("0000000000000000 "));
    }

    /**
     * Asks for the value of the given lazy variable, as a click on its "Show value" link in the Variables view does, and
     * waits until it is shown.
     */
    private void showValue(@NotNull DAPValue value) {
        var tree = new XDebuggerTree(getProject(), new DAPDebuggerEditorsProvider(null, null), null,
                XDebuggerActions.VARIABLES_TREE_POPUP_GROUP, null);
        Disposer.register(getTestRootDisposable(), tree);
        var node = new XValueNodeImpl(tree, null, value.getName(), value);
        await("the \"Show value\" link of " + value.getName(), () -> node.getFullValueEvaluator() != null);
        var evaluated = new CompletableFuture<String>();
        node.getFullValueEvaluator().startEvaluation((XFullValueEvaluationCallback) Proxy.newProxyInstance(
                XFullValueEvaluationCallback.class.getClassLoader(), new Class<?>[]{XFullValueEvaluationCallback.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "evaluated" -> evaluated.complete((String) args[0]);
                    case "errorOccurred" -> evaluated.completeExceptionally(new AssertionError(args[0]));
                    case "isObsolete" -> false;
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    default -> null;
                }));
        await("the value of " + value.getName(), evaluated);
    }

    /**
     * Updates "View Memory" with the given value selected in the Variables view, and returns its event.
     */
    private @NotNull AnActionEvent viewMemory(@NotNull DAPValue value) {
        var tree = new XDebuggerTree(getProject(), new DAPDebuggerEditorsProvider(null, null), null,
                XDebuggerActions.VARIABLES_TREE_POPUP_GROUP, null);
        Disposer.register(getTestRootDisposable(), tree);
        var node = new XValueNodeImpl(tree, null, value.getName(), value);
        var action = ActionManager.getInstance().getAction("DAP.ViewMemory");
        var event = TestActionEvent.createTestEvent(action, SimpleDataContext.builder()
                .add(XDebuggerTree.SELECTED_NODES, List.of(node))
                .add(CommonDataKeys.PROJECT, getProject())
                .build());
        action.update(event);
        return event;
    }
}
