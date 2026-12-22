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
package com.redhat.devtools.lsp4ij.settings.ui;

import com.google.common.net.InetAddresses;
import com.intellij.openapi.ui.ValidationInfo;
import com.intellij.ui.PortField;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBRadioButton;
import com.intellij.ui.components.JBTextField;
import com.intellij.util.ui.JBUI;
import com.redhat.devtools.lsp4ij.server.definition.launching.TransportSupport;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import com.redhat.devtools.lsp4ij.ui.FormPanelBuilder;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.*;
import javax.swing.text.DefaultFormatterFactory;
import javax.swing.text.NumberFormatter;
import java.awt.event.ItemEvent;
import java.net.InetAddress;
import java.text.DecimalFormat;
import java.text.ParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static com.redhat.devtools.lsp4ij.LanguageServerBundle.message;
import static com.redhat.devtools.lsp4ij.LanguageServerBundle.messageHtmlBody;
import static com.redhat.devtools.lsp4ij.LanguageServerBundle.messageHtml;

/**
 * The transport of a user-defined language server in its Server tab: the standard input and output of its process, or
 * a socket, in one of three modes, with its port. The socket's fields show only for a socket, the host only for a
 * language server which runs already, and the choice of a free port only for a language server which LSP4IJ starts.
 * <p>
 * The transport of a user-defined debug adapter ({@link #forDebugAdapter(String)}) has one socket mode only, in which
 * LSP4IJ starts the debug adapter and connects to it, so it has neither the modes nor the host (#2563).
 */
@ApiStatus.Internal
public final class TransportFields {

    private static final int GAP = 12;
    private static final int MAX_PORT = 65_535;
    private static final Pattern HOST_NAME =
            Pattern.compile("[A-Za-z0-9_]([A-Za-z0-9_-]*[A-Za-z0-9_])?(\\.[A-Za-z0-9_]([A-Za-z0-9_-]*[A-Za-z0-9_])?)*\\.?");

    private final JBRadioButton stdio = new JBRadioButton(message("language.server.transport.stdio"));
    private final JBRadioButton socket = new JBRadioButton(message("language.server.transport.socket"));
    private final JBRadioButton attach = new JBRadioButton(message("language.server.socket.attach"));
    private final JBRadioButton startAndConnect = new JBRadioButton(message("language.server.socket.startAndConnect"));
    private final JBRadioButton startAndAccept = new JBRadioButton(message("language.server.socket.startAndAccept"));
    private final JBTextField host = new JBTextField();
    private final JBRadioButton autoPort = new JBRadioButton(message("language.server.socket.port.auto"));
    private final JBRadioButton fixedPort = new JBRadioButton(message("language.server.socket.port.fixed"));
    private final PortField port = new PortField(0, 0);
    private final JBLabel socketLabel = new JBLabel(message("language.server.socket"));
    // the other modes' rows have no label, so "Socket:" stands on the row of the first mode
    private final JBLabel startAndConnectLabel = new JBLabel();
    private final JBLabel startAndAcceptLabel = new JBLabel();
    private final JBLabel hostLabel = new JBLabel(message("language.server.socket.host"));
    private final JBLabel portLabel = new JBLabel(message("language.server.socket.port"));
    private final JBLabel portHint = new JBLabel(message("language.server.socket.port.hint", UserDefinedTransport.PORT_MACRO));
    private final JBLabel attachPortHint = new JBLabel(message("language.server.socket.port.attach.hint"));
    private final JBLabel stdioOnlyHint = new JBLabel(message("language.server.transport.stdio.only"));
    private final JBLabel socketOnlyHint = new JBLabel(message("language.server.transport.socket.only"));
    // A hint for each socket mode which the template lists, in the order of the list
    private final List<JBLabel> templateSocketHints = Arrays.stream(UserDefinedTransport.Mode.values())
            .filter(mode -> mode != UserDefinedTransport.Mode.STDIO)
            .map(mode -> new JBLabel())
            .toList();
    private final JPanel transportRow = row(GAP, stdio, socket);
    // Auto and Fixed have a row of their own, whose gaps hide with them, so the port lines up with the host without them
    private final JPanel portChoice = row(GAP, autoPort, fixedPort);
    private final JPanel portRow = row(0, portChoice, port);
    // Each socket mode in a row of its own: the Kotlin UI DSL, which lays out the form, refuses a radio button which is
    // the field of a row, outside a button group of the DSL (#2798)
    private final JPanel attachRow = row(0, attach);
    private final JPanel startAndConnectRow = row(0, startAndConnect);
    private final JPanel startAndAcceptRow = row(0, startAndAccept);
    private final List<Runnable> changeListeners = new ArrayList<>();
    private List<TransportSupport> supportedTransports = List.of();
    // False for a debug adapter, whose only socket mode is START_AND_CONNECT: its fields have no mode and no host
    private final boolean hasSocketModes;

    TransportFields() {
        this(true);
    }

    private TransportFields(boolean hasSocketModes) {
        this.hasSocketModes = hasSocketModes;
        group(stdio, socket);
        group(attach, startAndConnect, startAndAccept);
        group(autoPort, fixedPort);
        host.getEmptyText().setText(InetAddress.getLoopbackAddress().getHostAddress());
        hostLabel.setLabelFor(host);
        portLabel.setLabelFor(port);
        portHint.setForeground(JBUI.CurrentTheme.ContextHelp.FOREGROUND);
        attachPortHint.setForeground(JBUI.CurrentTheme.ContextHelp.FOREGROUND);
        stdioOnlyHint.setForeground(JBUI.CurrentTheme.ContextHelp.FOREGROUND);
        socketOnlyHint.setForeground(JBUI.CurrentTheme.ContextHelp.FOREGROUND);
        templateSocketHints.forEach(hint -> hint.setForeground(JBUI.CurrentTheme.ContextHelp.FOREGROUND));
        typedPortCommits();
        setTransport(UserDefinedTransport.STDIO);
        for (var button : List.of(stdio, socket, attach, startAndConnect, startAndAccept, autoPort, fixedPort)) {
            // a click deselects one button and selects another: update once, for the selection
            button.addItemListener(event -> {
                if (event.getStateChange() == ItemEvent.SELECTED) {
                    update();
                }
            });
        }
        port.addChangeListener(event -> update());
    }

    /**
     * Returns the transport fields of a user-defined debug adapter: the standard input and output of its process, or a
     * socket on a port which is Auto or Fixed. A debug adapter has one socket mode only, in which LSP4IJ starts it, it
     * listens, and LSP4IJ connects to it ({@link UserDefinedTransport.Mode#START_AND_CONNECT}): connecting to one which
     * runs already is what an attach does, and the DAP client never listens for a debug adapter to connect. So the
     * fields have neither the socket modes nor the host, and a socket is always in that mode.
     *
     * @param portHint the hint under the port, which says what Auto means for a debug adapter.
     * @return the transport fields of a debug adapter.
     */
    public static @NotNull TransportFields forDebugAdapter(@NotNull @Nls String portHint) {
        var fields = new TransportFields(false);
        fields.portHint.setText(portHint);
        return fields;
    }

    /**
     * Returns the host field of a language server which runs already.
     */
    @NotNull JBTextField getHostField() {
        return host;
    }

    /**
     * Adds the rows of the transport to the given form.
     *
     * @param builder the form of the Server tab.
     */
    public void addTo(@NotNull FormPanelBuilder builder) {
        if (!hasSocketModes) {
            // Neither the modes, nor the host, nor the hints of a template, which a debug adapter hasn't got
            builder.addLabeledComponent(message("language.server.transport"), transportRow);
            builder.addLabeledComponent(portLabel, portRow);
            builder.addComponent(portHint).withoutGapAbove();
            return;
        }
        builder.addLabeledComponent(message("language.server.transport"), transportRow);
        builder.addComponent(stdioOnlyHint).withoutGapAbove();
        builder.addComponent(socketOnlyHint).withoutGapAbove();
        builder.addLabeledComponent(socketLabel, attachRow);
        builder.addLabeledComponent(startAndConnectLabel, startAndConnectRow);
        builder.addLabeledComponent(startAndAcceptLabel, startAndAcceptRow);
        templateSocketHints.forEach(hint -> builder.addComponent(hint).withoutGapAbove());
        builder.addLabeledComponent(hostLabel, host);
        builder.addLabeledComponent(portLabel, portRow);
        builder.addComponent(portHint).withoutGapAbove();
        builder.addComponent(attachPortHint).withoutGapAbove();
    }

    /**
     * Adds a listener which runs when the transport changes.
     *
     * @param listener the listener.
     */
    public void addChangeListener(@NotNull Runnable listener) {
        changeListeners.add(listener);
    }

    /**
     * Shows what the template of the language server says of its transports: a hint says that a language server talks
     * only over its standard input and output, or only over a socket, and one for each socket mode which it supports
     * names the mode, and the argument. Every transport can still be chosen, as a template is also the starting point
     * of a language server of one's own; a socket for a language server which talks only over its standard input and
     * output, and the standard input and output for one which talks only over a socket, are warnings of
     * {@link #validateForTemplate()}. Without a word from the template, no hint shows.
     *
     * @param supportedTransports the transports which the template lists, empty if it lists none.
     */
    void setSupportedTransports(@NotNull List<TransportSupport> supportedTransports) {
        this.supportedTransports = List.copyOf(supportedTransports);
        if (!socket.isSelected()) {
            // A socket chosen later starts in the mode which the template lists, and a socket mode chosen already, as
            // in saved settings, stays
            supportedTransports.stream()
                    .filter(t -> t.mode() != UserDefinedTransport.Mode.STDIO)
                    .findFirst()
                    .ifPresent(t -> modeButton(t.mode()).setSelected(true));
        }
        update();
    }

    /**
     * Returns the transport which the fields show.
     *
     * @return the transport which the fields show.
     */
    @NotNull
    public UserDefinedTransport getTransport() {
        if (!socket.isSelected()) {
            return UserDefinedTransport.STDIO;
        }
        if (!hasSocketModes) {
            return new UserDefinedTransport(UserDefinedTransport.Mode.START_AND_CONNECT, null,
                    autoPort.isSelected() ? 0 : port.getNumber());
        }
        if (attach.isSelected()) {
            String text = host.getText().trim();
            return new UserDefinedTransport(UserDefinedTransport.Mode.ATTACH, text.isEmpty() ? null : text, port.getNumber());
        }
        var mode = startAndConnect.isSelected()
                ? UserDefinedTransport.Mode.START_AND_CONNECT
                : UserDefinedTransport.Mode.START_AND_ACCEPT;
        return new UserDefinedTransport(mode, null, autoPort.isSelected() ? 0 : port.getNumber());
    }

    /**
     * Shows the given transport. For the standard input and output, the socket's fields keep their defaults: a
     * language server which connects to LSP4IJ, on a free port. The fields of a debug adapter show any socket in their
     * only mode, without its host.
     *
     * @param transport the transport.
     */
    public void setTransport(@NotNull UserDefinedTransport transport) {
        var mode = hasSocketModes || transport.mode() == UserDefinedTransport.Mode.STDIO
                ? transport.mode()
                : UserDefinedTransport.Mode.START_AND_CONNECT;
        switch (mode) {
            case STDIO -> {
                stdio.setSelected(true);
                startAndAccept.setSelected(true);
            }
            case ATTACH -> {
                socket.setSelected(true);
                attach.setSelected(true);
            }
            case START_AND_CONNECT -> {
                socket.setSelected(true);
                startAndConnect.setSelected(true);
            }
            case START_AND_ACCEPT -> {
                socket.setSelected(true);
                startAndAccept.setSelected(true);
            }
        }
        host.setText(hasSocketModes && transport.host() != null ? transport.host() : "");
        (transport.port() == 0 ? autoPort : fixedPort).setSelected(true);
        port.setNumber(transport.port());
        update();
    }

    /**
     * Returns an error when the host or the port can't be used: the host of a language server which runs already is a
     * plain host name or IP address, without a scheme or a port; such a language server needs its port, since LSP4IJ
     * can't choose one for it; and a fixed port isn't 0, which would be Auto once saved.
     *
     * @return the error of the host or port, or null if they can be used.
     */
    @Nullable
    public ValidationInfo validate() {
        if (!socket.isSelected()) {
            return null;
        }
        String hostText = host.getText().trim();
        if (attach.isSelected() && !hostText.isEmpty() && !isHost(hostText)) {
            return new ValidationInfo(message("language.server.validation.socket.host"), host);
        }
        if (port.getNumber() != 0) {
            return null;
        }
        if (attach.isSelected()) {
            return new ValidationInfo(message("language.server.validation.socket.port"), port);
        }
        if (fixedPort.isSelected()) {
            return new ValidationInfo(message("language.server.validation.socket.port.fixed"), port);
        }
        return null;
    }

    /**
     * Returns the error of a transport that can serve one language server instance only, for a language server with
     * several instances: a running language server, which every instance would reach, or a fixed port, on which only
     * one of them can listen or be reached.
     *
     * @return the error of the transport, or null if each instance can have one of its own.
     */
    @Nullable
    ValidationInfo validateForServerInstances() {
        if (!socket.isSelected()) {
            return null;
        }
        if (attach.isSelected()) {
            return new ValidationInfo(messageHtmlBody("language.server.validation.socket.instances.attach"), attach);
        }
        if (fixedPort.isSelected()) {
            return new ValidationInfo(messageHtmlBody("language.server.validation.socket.instances.port"), port);
        }
        return null;
    }

    /**
     * Returns a warning when a socket is chosen for a language server whose template lists only the standard input and
     * output, or the standard input and output for one whose template lists only socket modes. It is a warning, which
     * doesn't block OK or Apply: the template may be the starting point of a language server of one's own, which does
     * talk over the other transport, and saved settings with it keep working.
     *
     * @return the warning, or null for a transport which the template lists, or for a template which lists both stdio
     * and a socket mode, or no transports.
     */
    @Nullable
    ValidationInfo validateForTemplate() {
        if (socket.isSelected() && listsOnlyStdio()) {
            return new ValidationInfo(message("language.server.validation.socket.stdio.only"), socket)
                    .asWarning()
                    .withOKEnabled();
        }
        if (stdio.isSelected() && TransportSupport.talksOnlyOverASocket(supportedTransports)) {
            return new ValidationInfo(message("language.server.validation.stdio.socket.only"), stdio)
                    .asWarning()
                    .withOKEnabled();
        }
        return null;
    }

    /**
     * Returns true if the template lists transports, and none of them is a socket.
     */
    private boolean listsOnlyStdio() {
        return !supportedTransports.isEmpty() && supportedTransports.stream()
                .allMatch(transport -> transport.mode() == UserDefinedTransport.Mode.STDIO);
    }

    /**
     * Shows the fields which the selected transport uses, and tells the listeners.
     */
    private void update() {
        boolean isSocket = socket.isSelected();
        boolean isAttach = isSocket && attach.isSelected();
        for (var component : List.of(socketLabel, attach, attachRow, startAndConnectLabel, startAndConnect,
                startAndConnectRow, startAndAcceptLabel, startAndAccept, startAndAcceptRow)) {
            component.setVisible(isSocket && hasSocketModes);
        }
        hostLabel.setVisible(isAttach);
        host.setVisible(isAttach);
        portLabel.setVisible(isSocket);
        portRow.setVisible(isSocket);
        // LSP4IJ can't choose the port of a language server which runs already
        portChoice.setVisible(!isAttach);
        port.setEnabled(isAttach || fixedPort.isSelected());
        portHint.setVisible(isSocket && !isAttach);
        attachPortHint.setVisible(isAttach && port.getNumber() == 0);
        stdioOnlyHint.setVisible(listsOnlyStdio());
        socketOnlyHint.setVisible(TransportSupport.talksOnlyOverASocket(supportedTransports));
        // The first entry of each socket mode, whose argument the command gets
        List<String> socketHints = supportedTransports.stream()
                .filter(transport -> transport.mode() != UserDefinedTransport.Mode.STDIO)
                .collect(Collectors.toMap(TransportSupport::mode, transport -> transport, (first, other) -> first,
                        LinkedHashMap::new))
                .values().stream()
                .map(this::templateSocketHint)
                .toList();
        for (int i = 0; i < templateSocketHints.size(); i++) {
            var hint = templateSocketHints.get(i);
            hint.setText(i < socketHints.size() ? socketHints.get(i) : "");
            hint.setVisible(isSocket && i < socketHints.size());
        }
        var parent = transportRow.getParent();
        if (parent != null) {
            parent.revalidate();
            parent.repaint();
        }
        changeListeners.forEach(Runnable::run);
    }

    /**
     * Makes the port field take each valid port as it is typed, not only once it loses the focus, so that validation
     * never sees a port the user has already replaced, and shows no port, 0, as an empty field rather than as a port.
     */
    private void typedPortCommits() {
        if (!(port.getEditor() instanceof JSpinner.DefaultEditor editor)) {
            return;
        }
        var formatter = new NumberFormatter(new DecimalFormat("#")) {
            @Override
            public String valueToString(Object value) throws ParseException {
                return value instanceof Number number && number.intValue() == 0 ? "" : super.valueToString(value);
            }

            @Override
            public Object stringToValue(String text) throws ParseException {
                return text == null || text.isBlank() ? 0 : super.stringToValue(text);
            }
        };
        formatter.setValueClass(Integer.class);
        formatter.setMinimum(0);
        formatter.setMaximum(MAX_PORT);
        formatter.setCommitsOnValidEdit(true);
        editor.getTextField().setFormatterFactory(new DefaultFormatterFactory(formatter));
    }

    /**
     * Returns true if the given text is an IP address, IPv6 too, or a host name: letters, digits, hyphens and
     * underscores, in labels which dots separate, the last of which isn't a number, so that a mistyped IP address such
     * as {@code 999.1.1.1} fails it, and a host name such as {@code 3d-printer} passes. A scheme such as
     * {@code http://}, a port, or a space fails it too.
     */
    private static boolean isHost(@NotNull String text) {
        if (InetAddresses.isInetAddress(text)) {
            return true;
        }
        String name = text.endsWith(".") ? text.substring(0, text.length() - 1) : text;
        String lastLabel = name.substring(name.lastIndexOf('.') + 1);
        return HOST_NAME.matcher(text).matches() && !lastLabel.chars().allMatch(Character::isDigit);
    }

    /**
     * Returns the hint of a socket mode which the template lists: the mode, and the argument of the command for it.
     */
    private @NotNull String templateSocketHint(@NotNull TransportSupport transport) {
        String mode = modeButton(transport.mode()).getText();
        return transport.argument() != null
                ? messageHtml("language.server.socket.template.hint", transport.argument(), mode)
                : messageHtml("language.server.socket.template.mode.hint", mode);
    }

    private @NotNull JBRadioButton modeButton(@NotNull UserDefinedTransport.Mode mode) {
        return switch (mode) {
            case STDIO -> stdio;
            case ATTACH -> attach;
            case START_AND_CONNECT -> startAndConnect;
            case START_AND_ACCEPT -> startAndAccept;
        };
    }

    private static void group(@NotNull AbstractButton... buttons) {
        var group = new ButtonGroup();
        for (var button : buttons) {
            group.add(button);
        }
    }

    /**
     * Returns a row of the given components, each followed by the given gap.
     */
    private static @NotNull JPanel row(int gap, @NotNull JComponent... components) {
        var row = new JPanel();
        row.setLayout(new BoxLayout(row, BoxLayout.X_AXIS));
        for (var component : components) {
            component.setMaximumSize(component.getPreferredSize());
            row.add(component);
            row.add(Box.createHorizontalStrut(JBUI.scale(gap)));
        }
        row.add(Box.createHorizontalGlue());
        return row;
    }
}
