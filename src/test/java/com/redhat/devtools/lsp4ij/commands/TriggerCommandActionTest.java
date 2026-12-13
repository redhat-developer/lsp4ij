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
package com.redhat.devtools.lsp4ij.commands;

import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.ActionPlaces;
import com.intellij.openapi.actionSystem.ActionUiKind;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.redhat.devtools.lsp4ij.commands.editor.TriggerCommandAction;
import org.eclipse.lsp4j.Command;
import org.jetbrains.annotations.NotNull;

import java.util.concurrent.atomic.AtomicReference;

/**
 * A command of a language server which triggers an action of the IDE, as {@code editor.action.triggerSuggest} does,
 * runs it in the selected editor, at the place of the command, from the kind of UI of that place.
 */
public class TriggerCommandActionTest extends BasePlatformTestCase {

    private static final String TRIGGERED_ACTION_ID = "lsp4ij.test.TriggeredAction";

    private final AtomicReference<AnActionEvent> triggered = new AtomicReference<>();

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        ActionManager.getInstance().registerAction(TRIGGERED_ACTION_ID, new AnAction() {
            @Override
            public void actionPerformed(@NotNull AnActionEvent e) {
                triggered.set(e);
            }
        });
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            ActionManager.getInstance().unregisterAction(TRIGGERED_ACTION_ID);
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testTheActionIsTriggeredInTheSelectedEditorFromThePopupOfItsPlace() {
        myFixture.configureByText("test.txt", "text");

        perform(new TriggerCommandAction(TRIGGERED_ACTION_ID, ActionPlaces.EDITOR_POPUP, ActionUiKind.POPUP));

        var event = triggered.get();
        assertNotNull("the action is triggered", event);
        assertEquals(ActionPlaces.EDITOR_POPUP, event.getPlace());
        assertTrue("from a popup", event.isFromContextMenu());
        assertSame(myFixture.getEditor(), event.getData(CommonDataKeys.EDITOR));
        assertSame(getProject(), event.getProject());
    }

    public void testWithoutAKindOfUiTheActionIsTriggeredFromNone() {
        myFixture.configureByText("test.txt", "text");

        perform(new TriggerCommandAction(TRIGGERED_ACTION_ID, ActionPlaces.UNKNOWN));

        var event = triggered.get();
        assertNotNull("the action is triggered", event);
        assertEquals(ActionPlaces.UNKNOWN, event.getPlace());
        assertSame(ActionUiKind.NONE, event.getUiKind());
        assertSame(myFixture.getEditor(), event.getData(CommonDataKeys.EDITOR));
    }

    /**
     * Performs the given action as the command of a language server does ({@link CommandExecutor}), and waits until
     * it has run, on the event dispatch thread or not.
     */
    private void perform(@NotNull TriggerCommandAction action) {
        var command = new LSPCommand(new Command("Trigger", "editor.action.triggerSuggest"),
                getClass().getClassLoader());
        var dataContext = SimpleDataContext.builder()
                .add(CommonDataKeys.PROJECT, getProject())
                .add(CommandExecutor.LSP_COMMAND, command)
                .build();
        action.actionPerformed(AnActionEvent.createEvent(dataContext, null, ActionPlaces.UNKNOWN, ActionUiKind.NONE,
                null));
        PlatformTestUtil.waitWithEventsDispatching("the action is triggered", () -> triggered.get() != null, 10);
    }
}
