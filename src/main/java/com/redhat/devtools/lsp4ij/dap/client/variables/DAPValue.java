/*******************************************************************************
 * Copyright (c) 2025 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.dap.client.variables;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.util.ThreeState;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.xdebugger.XSourcePosition;
import com.intellij.xdebugger.frame.*;
import com.intellij.xdebugger.frame.presentation.XValuePresentation;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.client.DAPClient;
import com.redhat.devtools.lsp4ij.dap.client.DAPStackFrame;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import org.eclipse.lsp4j.debug.EvaluateArguments;
import org.eclipse.lsp4j.debug.EvaluateArgumentsContext;
import org.eclipse.lsp4j.debug.Variable;
import org.eclipse.lsp4j.debug.VariablePresentationHintAttributes;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.*;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * Debug Adapter Protocol (DAP) value.
 */
public class DAPValue extends XNamedValue {

    private static final Logger LOGGER = LoggerFactory.getLogger(DAPValue.class);

    /**
     * How long "Jump to Source" waits for the DAP server to locate the declaration of a variable, before it searches the
     * name instead: IntelliJ 2026.3's split debugger waits at most 10 seconds for the position, and a DAP server which
     * never answers must not leave the user without one.
     */
    static final int DECLARATION_TIMEOUT_SECONDS = 3;

    // How long the "Jump to Source" of this value waits for the DAP server, which only a test changes
    private volatile @NotNull Duration declarationTimeout = Duration.ofSeconds(DECLARATION_TIMEOUT_SECONDS);

    @NotNull
    private final DAPStackFrame stackFrame;
    @NotNull
    private final Variable variable;
    private final @Nullable Integer parentVariablesReference;
    // The names from the scope, or the Evaluate result, down to this value
    private final @NotNull List<String> path;
    @Nullable
    private final Icon icon;
    // The variable with the value of a lazy variable, once the user asked for it
    private volatile @Nullable Variable resolved;
    // The "Show value" link of a lazy variable, which asks for the value once, for the link and for "Set Value...", and
    // the node which shows it, which shows the value once it is there
    private @Nullable DAPLazyValueEvaluator lazyValue;
    private volatile @Nullable XValueNode lazyNode;
    // Whether "Set Value..." is offered depends on the value as the DAP server described it when the value was created,
    // and on the capabilities which the DAP server had then: IntelliJ 2026.3 asks once whether a value can be set, when
    // it shows the value, and asks for its modifier again when the value is set. What changes later, such as the value
    // of a lazy variable, is checked when the value is set, so that "Set Value..." never does nothing.
    private final boolean readOnly;
    private final boolean supportedSetVariable;
    private final boolean supportedSetExpression;

    public DAPValue(@NotNull DAPStackFrame stackFrame,
                    @NotNull Variable variable,
                    @Nullable Integer parentVariablesReference) {
        this(stackFrame, variable, parentVariablesReference, List.of());
    }

    /**
     * @param stackFrame               the stack frame of the value.
     * @param variable                 the DAP variable.
     * @param parentVariablesReference the 'variablesReference' of the value's parent, or null if it has none.
     * @param parentPath               the names from the scope, or the Evaluate result, down to the value's parent, which
     *                                 tell a lazy variable which has no 'evaluateName' when it is listed again.
     */
    public DAPValue(@NotNull DAPStackFrame stackFrame,
                    @NotNull Variable variable,
                    @Nullable Integer parentVariablesReference,
                    @NotNull List<String> parentPath) {
        super(variable.getName());
        this.stackFrame = stackFrame;
        this.variable = variable;
        this.parentVariablesReference = parentVariablesReference;
        this.path = Stream.concat(parentPath.stream(), Stream.of(variable.getName())).toList();
        var client = getClient();
        this.icon = client.getServerDescriptor().getVariableSupport().getIcon(variable);
        this.readOnly = isReadOnly(variable);
        this.supportedSetVariable = client.isSupportsSetVariable();
        this.supportedSetExpression = client.isSupportsSetExpression();
    }

    @Override
    public void computePresentation(@NotNull XValueNode node, @NotNull XValuePlace place) {
        DAPLazyValueEvaluator lazy = resolved == null ? getLazyValue() : null;
        if (lazy != null) {
            lazyNode = node;
            if (stackFrame.isShownLazyVariable(getLazyVariableKey())) {
                // The user asked for its value in this stop, before IntelliJ listed the variables again, as it does
                // after "Set Value...": it shows its value again, or, if the debug adapter doesn't give it, the link
                lazy.request().whenComplete((value, error) -> {
                    if (value == null) {
                        showLazy(node, lazy);
                    }
                });
                return;
            }
            showLazy(node, lazy);
            return;
        }
        Variable shown = getShownVariable();
        node.setPresentation(icon, getPresentation(shown), shown.getVariablesReference() > 0);
        if (place == XValuePlace.TREE) {
            // Not in the hint of the editor, which shows a link for any full value evaluator, while "Copy Value" is
            // an action of the trees
            var clipboard = getClipboardValue(shown);
            if (clipboard != null) {
                node.setFullValueEvaluator(clipboard);
            }
        }
    }

    /**
     * Returns what "Copy Value" copies from this value, when the debug adapter supports the clipboard context of the
     * 'evaluate' request and this value has an expression: its expression evaluated for the clipboard in its frame, or
     * the value shown if the debug adapter gives none, as when the program ran since (#2838). Returns null otherwise:
     * "Copy Value" then copies the value shown.
     */
    private @Nullable DAPClipboardValueEvaluator getClipboardValue(@NotNull Variable shown) {
        DAPClient client = getClient();
        String expression = getExpression();
        var server = client.getDebugProtocolServer();
        if (server == null || StringUtils.isBlank(expression) || !client.isSupportsClipboardContext()) {
            return null;
        }
        var args = new EvaluateArguments();
        args.setExpression(expression);
        args.setFrameId(stackFrame.getFrameId());
        args.setContext(EvaluateArgumentsContext.CLIPBOARD);
        args.setFormat(client.getValueFormat());
        // The frame id is valid only during the stop of the frame: the request is written under the lock of the epoch,
        // on the calling thread, as LSP4J writes it
        return new DAPClipboardValueEvaluator(shown.getValue() != null ? shown.getValue() : "",
                () -> CompletableFuture.supplyAsync(() -> client.sendInExecutionEpoch(stackFrame,
                                () -> server.evaluate(args), DAPBundle.message("dap.variables.lazy.stale")),
                        AppExecutorUtil.getAppExecutorService()).thenCompose(Function.identity()));
    }

    /**
     * Shows a lazy variable with the placeholder value which the debug adapter gives, and the "Show value" link: getting
     * the value may run code, so it is asked for only when the user asks for it.
     */
    private void showLazy(@NotNull XValueNode node, @NotNull DAPLazyValueEvaluator lazy) {
        node.setPresentation(icon, getPresentation(variable), false);
        node.setFullValueEvaluator(lazy);
    }

    /**
     * Returns the "Show value" link of this value, which asks for its value once, if it is a lazy variable which can ask
     * for it, and null otherwise.
     */
    private synchronized @Nullable DAPLazyValueEvaluator getLazyValue() {
        if (lazyValue == null && DAPLazyValueEvaluator.isLazy(variable)) {
            DAPClient client = getClient();
            var server = client.getDebugProtocolServer();
            if (server != null) {
                // The 'variablesReference' of the lazy variable is valid only during the stop of its frame: the debug
                // adapter may give it to another variable at the next stop, whose getter asking for it would run. The
                // request is written under the lock of the epoch, on the calling thread, as LSP4J writes it
                lazyValue = new DAPLazyValueEvaluator(server, variable.getVariablesReference(),
                        client.getValueFormat(), this::showValue,
                        request -> CompletableFuture.supplyAsync(() -> client.sendInExecutionEpoch(stackFrame, request,
                                        DAPBundle.message("dap.variables.lazy.stale")), AppExecutorUtil.getAppExecutorService())
                                .thenCompose(Function.identity()));
            }
        }
        return lazyValue;
    }

    /**
     * Shows the variable with the value of this lazy variable, which the debug adapter gave, in place of the lazy
     * variable, and remembers that the user asked for it, so that it is shown when the variables are listed again in
     * this stop.
     */
    private void showValue(@NotNull Variable value) {
        resolved = value;
        stackFrame.setShownLazyVariable(getLazyVariableKey());
        XValueNode node = lazyNode;
        if (node != null) {
            node.setPresentation(icon, getPresentation(value), value.getVariablesReference() > 0);
        }
    }

    /**
     * Returns what tells this lazy variable when the debug adapter lists it again, as after "Set Value...", when its
     * 'variablesReference' and that of its parent may have changed: its 'evaluateName', and else the names from its
     * scope down to it.
     *
     * @return what tells this lazy variable when it is listed again.
     */
    @NotNull LazyVariableKey getLazyVariableKey() {
        String evaluateName = variable.getEvaluateName();
        return StringUtils.isNotBlank(evaluateName) ?
                new LazyVariableKey(evaluateName, List.of()) : new LazyVariableKey(null, path);
    }

    /**
     * What tells a lazy variable when the debug adapter lists it again: its 'evaluateName', or, without one, the names
     * from its scope down to it.
     *
     * @param evaluateName the 'evaluateName' of the variable, or null if it has none.
     * @param path         the names from the scope down to the variable when it has no 'evaluateName', and else empty.
     */
    public record LazyVariableKey(@Nullable String evaluateName, @NotNull List<String> path) {
    }

    /**
     * Gives the text which "Set Value..." starts from: the value which this value shows. The value of a lazy variable
     * is asked for first, as "Show value" does, and shown, so that the editor never starts from the placeholder which
     * the debug adapter gives instead of the value. If the debug adapter doesn't give the value, the editor starts
     * empty.
     *
     * @param callback the callback of "Set Value...", which takes the text.
     */
    void calculateInitialValueEditorText(@NotNull XValueModifier.XInitialValueCallback callback) {
        if (resolved != null || !DAPLazyValueEvaluator.isLazy(variable)) {
            callback.setValue(getShownVariable().getValue());
            return;
        }
        DAPLazyValueEvaluator lazy = getLazyValue();
        if (lazy == null) {
            callback.setValue("");
            return;
        }
        lazy.request().whenComplete((value, error) -> {
            if (error != null) {
                LOGGER.warn("Cannot get the value of the lazy variable '{}' to set it: {}", getName(), error.getMessage());
            }
            callback.setValue(value != null && value.getValue() != null ? value.getValue() : "");
        });
    }

    /**
     * Returns the variable which this value shows: the variable with the value of a lazy variable once the user asked
     * for it, and the variable itself otherwise.
     *
     * @return the variable which this value shows.
     */
    public @NotNull Variable getShownVariable() {
        Variable value = resolved;
        return value != null ? value : variable;
    }

    @Override
    public void computeChildren(@NotNull XCompositeNode node) {
        var server = getClient().getDebugProtocolServer();
        if (server == null) {
            return;
        }

        Variable shown = getShownVariable();
        int parentVariablesReference = shown.getVariablesReference();
        // a large variable, such as a large array, is read a page at a time
        new DAPVariableChildren(server, shown, getClient().getValueFormat(),
                child -> new DAPValue(stackFrame, child, parentVariablesReference, path))
                .load(node);
    }

    @Nullable
    @Override
    public XValueModifier getModifier() {
        var client = getClient();
        // A capability which the DAP server turns on later offers "Set Value...", and one which it turns off later
        // keeps it, so that the modifier which IntelliJ 2026.3 asks for when the value is set is never gone
        var request = getSetValueRequest(supportedSetVariable || client.isSupportsSetVariable(),
                supportedSetExpression || client.isSupportsSetExpression(), parentVariablesReference, readOnly,
                getAssignableExpression(parentVariablesReference, variable));
        if (request instanceof SetValueRequest.SetVariable) {
            return new DAPValueModifier(this);
        }
        if (request instanceof SetValueRequest.SetExpression setExpression) {
            return new DAPExpressionModifier(this, setExpression.expression());
        }
        // Disable the 'Set Value...' menu and F2.
        return null;
    }

    /**
     * The DAP request which sets a value.
     */
    sealed interface SetValueRequest {

        /**
         * The 'setVariable' request, which names the variable in the container of its parent 'variablesReference'.
         */
        record SetVariable() implements SetValueRequest {
        }

        /**
         * The 'setExpression' request, which assigns the value to an expression.
         *
         * @param expression the expression which the value is assigned to.
         */
        record SetExpression(@NotNull String expression) implements SetValueRequest {
        }
    }

    /**
     * Returns the DAP request which sets a value, or null if it can't be set, as when the DAP server marks the value as
     * read-only:
     * <ul>
     *     <li>a variable with the 'variablesReference' of its parent is set with 'setVariable'. As in VS Code, it is
     *     set with 'setExpression' only when the DAP server can't set variables, by assigning to its 'evaluateName',
     *     if it has one.</li>
     *     <li>a value without a parent 'variablesReference', such as an Evaluate result, can't be named in
     *     'setVariable': it is set with 'setExpression', by assigning to the evaluated expression, which is its
     *     name.</li>
     * </ul>
     *
     * @param supportsSetVariable      true if the DAP server supports the 'setVariable' request.
     * @param supportsSetExpression    true if the DAP server supports the 'setExpression' request.
     * @param parentVariablesReference the 'variablesReference' of the value's parent, or null if it has none.
     * @param readOnly                 true if the DAP server marks the value as read-only.
     * @param expression               the expression which 'setExpression' would assign to: the evaluated expression
     *                                 of a value without a parent, and the 'evaluateName' of a variable, or null if it
     *                                 has none.
     * @return the DAP request which sets the value, or null if it can't be set.
     */
    static @Nullable SetValueRequest getSetValueRequest(boolean supportsSetVariable,
                                                        boolean supportsSetExpression,
                                                        @Nullable Integer parentVariablesReference,
                                                        boolean readOnly,
                                                        @Nullable String expression) {
        if (readOnly) {
            return null;
        }
        if (parentVariablesReference != null && supportsSetVariable) {
            return new SetValueRequest.SetVariable();
        }
        if (supportsSetExpression && StringUtils.isNotBlank(expression)) {
            return new SetValueRequest.SetExpression(expression);
        }
        return null;
    }

    /**
     * Returns the expression which gives this value when the debug adapter evaluates it: the evaluated expression of a
     * value without a parent 'variablesReference', such as an Evaluate result, and the 'evaluateName' of a variable,
     * or null if it has none.
     *
     * @return the expression of this value, or null.
     */
    public @Nullable String getExpression() {
        return getAssignableExpression(parentVariablesReference, getVariable());
    }

    /**
     * Returns the expression which 'setExpression' would assign a new value to: the evaluated expression of a value
     * without a parent 'variablesReference', such as an Evaluate result, which is its name, and the 'evaluateName' of
     * a variable, or null if it has none.
     *
     * @param parentVariablesReference the 'variablesReference' of the value's parent, or null if it has none.
     * @param variable                 the DAP variable.
     * @return the expression which 'setExpression' would assign a new value to, or null if there is none.
     */
    static @Nullable String getAssignableExpression(@Nullable Integer parentVariablesReference,
                                                    @NotNull Variable variable) {
        return parentVariablesReference == null ? variable.getName() : variable.getEvaluateName();
    }

    /**
     * Returns why this value can't be set now although "Set Value..." is offered, or null if it can: the DAP server
     * no longer supports the request which sets it, or marks the value which this value shows as read-only, such as
     * the value of a lazy variable once the user asked for it, or the new value of a 'setExpression'.
     *
     * @param supported true if the DAP server supports the request which sets this value now.
     * @return why this value can't be set now, or null if it can.
     */
    @Nullable @Nls String getWhyItCantBeSet(boolean supported) {
        if (!supported) {
            return DAPBundle.message("dap.variables.setValue.unsupported");
        }
        if (isReadOnly(getShownVariable())) {
            return DAPBundle.message("dap.variables.setValue.readOnly");
        }
        return null;
    }

    /**
     * Reports why a value can't be set as the error of a DAP server is reported: once "Set Value..." has closed its
     * editor. SetValueInplaceEditor sets the value before it closes the editor, and shows an error reported meanwhile
     * on that editor.
     *
     * @param callback the callback of "Set Value...".
     * @param why      why the value can't be set.
     */
    static void reportWhyItCantBeSet(@NotNull XValueModifier.XModificationCallback callback,
                                     @NotNull @Nls String why) {
        AppExecutorUtil.getAppExecutorService().execute(() -> callback.errorOccurred(why));
    }

    /**
     * Returns true if the DAP server marks the given variable as read-only with the 'readOnly' presentation hint
     * attribute, and false otherwise.
     *
     * @param variable the DAP variable.
     * @return true if the DAP server marks the given variable as read-only, and false otherwise.
     */
    static boolean isReadOnly(@NotNull Variable variable) {
        var hint = variable.getPresentationHint();
        var attributes = hint != null ? hint.getAttributes() : null;
        return attributes != null && Arrays.asList(attributes).contains(VariablePresentationHintAttributes.READ_ONLY);
    }

    @NotNull
    private XValuePresentation getPresentation(@NotNull Variable shown) {
        return getClient().getServerDescriptor().getVariableSupport().getValuePresentation(shown);
    }


    @Override
    public void computeSourcePosition(@NotNull XNavigatable navigatable) {
        // "Jump to Source", which may ask for it on the EDT
        setSourcePosition(getDeclarationSourcePosition(), navigatable);
    }

    /**
     * Returns the future of the position of the declaration of the variable which this value shows, which "Jump to
     * Source" opens, or else of the variable itself, such as a lazy variable whose value has no declaration. When the
     * variable has a 'declarationLocationReference', the DAP server is asked where the declaration is, with the
     * 'locations' request, off the calling thread, and only while the stop of the value's frame lasts: the reference is
     * valid only until the program resumes. The name of the variable is searched in the file of the frame, as for the
     * inline values, when neither variable has a reference, when the request fails or the stop has ended, when the DAP
     * server answers no location which can be opened, and when it doesn't locate the declaration within
     * {@link #DECLARATION_TIMEOUT_SECONDS} seconds.
     *
     * @return the future of the position of the declaration of the variable, which is null if neither the DAP server nor
     * the search finds it.
     */
    @NotNull CompletableFuture<@Nullable XSourcePosition> getDeclarationSourcePosition() {
        Integer shownReference = getDeclarationLocationReference(getShownVariable());
        // The value of a lazy variable, which the user asked for, may have no declaration of its own
        Integer reference = shownReference != null ? shownReference : getDeclarationLocationReference(variable);
        if (reference == null) {
            return getSourcePositionOfName();
        }
        DAPClient client = getClient();
        Duration timeout = declarationTimeout;
        return DAPLocations.locate(this, reference, DAPBundle.message("dap.variables.declaration.stale"))
                .thenComposeAsync(location -> DAPLocations.getSourcePosition(client, location),
                        AppExecutorUtil.getAppExecutorService())
                .orTimeout(timeout.toMillis(), TimeUnit.MILLISECONDS)
                .exceptionally(error -> {
                    Throwable cause = error instanceof CompletionException && error.getCause() != null ?
                            error.getCause() : error;
                    LOGGER.warn("Cannot locate the declaration of '{}', its name is searched instead: {}", getName(),
                            cause instanceof TimeoutException ?
                                    "no answer within " + timeout.toMillis() + " ms" : cause.getMessage());
                    return null;
                })
                .thenCompose(position -> position != null ?
                        CompletableFuture.completedFuture(position) : getSourcePositionOfName());
    }

    /**
     * Sets how long the "Jump to Source" of this value waits for the DAP server to locate the declaration, before it
     * searches the name instead, {@link #DECLARATION_TIMEOUT_SECONDS} seconds by default.
     *
     * @param declarationTimeout how long "Jump to Source" waits for the DAP server.
     */
    @TestOnly
    void setDeclarationTimeout(@NotNull Duration declarationTimeout) {
        this.declarationTimeout = declarationTimeout;
    }

    /**
     * Returns the 'declarationLocationReference' of the given variable, or null if it has none. As in VS Code, 0 is no
     * reference.
     *
     * @param variable the DAP variable.
     * @return the 'declarationLocationReference' of the variable, or null if it has none.
     */
    static @Nullable Integer getDeclarationLocationReference(@NotNull Variable variable) {
        Integer reference = variable.getDeclarationLocationReference();
        return reference != null && reference > 0 ? reference : null;
    }

    /**
     * Returns the future of the position of the variable's name in the file of the frame, as the language servers of
     * the file or its highlighter find it.
     */
    private @NotNull CompletableFuture<@Nullable XSourcePosition> getSourcePositionOfName() {
        return stackFrame.getSourcePositionFor(variable);
    }

    /**
     * Gives the source position to the navigatable once it is known, in a read action: the future may complete on a
     * pooled thread, and the navigatable of the inline values reads the document of the position.
     *
     * @param sourcePosition the future of the source position.
     * @param navigatable    the navigatable which takes the source position.
     */
    static void setSourcePosition(@NotNull CompletableFuture<@Nullable XSourcePosition> sourcePosition,
                                  @NotNull XNavigatable navigatable) {
        sourcePosition.thenAccept(position -> {
            if (position != null) {
                ApplicationManager.getApplication().runReadAction(() -> navigatable.setSourcePosition(position));
            }
        });
    }

    @NotNull
    @Override
    public ThreeState computeInlineDebuggerData(@NotNull XInlineDebuggerDataCallback callback) {
        // The value is shown where the name of the variable is, never at its declaration: a 'locations' request for
        // each value shown inline would cost too much
        setSourcePosition(getSourcePositionOfName(), callback::computed);
        return ThreeState.YES;
    }

    @Override
    public boolean canNavigateToSource() {
        return true;
    }

    @Override
    public boolean canNavigateToTypeSource() {
        return false;
    }

    @Override
    public void computeTypeSourcePosition(@NotNull XNavigatable navigatable) {

    }

    public @NotNull DAPClient getClient() {
        return stackFrame.getClient();
    }

    public @NotNull DAPStackFrame getStackFrame() {
        return stackFrame;
    }

    public @Nullable Integer getParentVariablesReference() {
        return parentVariablesReference;
    }

    public @NotNull Variable getVariable() {
        return variable;
    }
}
