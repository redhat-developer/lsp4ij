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

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.eclipse.lsp4j.ParameterInformation;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.SignatureHelp;
import org.eclipse.lsp4j.SignatureHelpContext;
import org.eclipse.lsp4j.SignatureHelpParams;
import org.eclipse.lsp4j.SignatureHelpTriggerKind;
import org.eclipse.lsp4j.SignatureInformation;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.eclipse.lsp4j.jsonrpc.json.MessageJsonHandler;
import org.eclipse.lsp4j.jsonrpc.messages.RequestMessage;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseMessage;
import org.eclipse.lsp4j.jsonrpc.services.ServiceEndpoints;
import org.eclipse.lsp4j.services.LanguageServer;
import org.junit.Test;

import java.util.List;

import static com.redhat.devtools.lsp4ij.internal.adapters.NoActiveParameterTypeAdapterFactory.NO_ACTIVE_PARAMETER;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * LSP 3.18 gives an {@code activeParameter} which is {@code null} the meaning of no active parameter, where an absent
 * one means the first parameter. LSP4J 1.0.0 reads both as {@code null}; LSP4IJ's compatibility adapters read the first
 * as {@link com.redhat.devtools.lsp4ij.internal.adapters.NoActiveParameterTypeAdapterFactory#NO_ACTIVE_PARAMETER}
 * (#2469).
 */
public class NoActiveParameterSerializationTest {

    private static MessageJsonHandler handler() {
        var handler = new MessageJsonHandler(ServiceEndpoints.getSupportedMethods(LanguageServer.class),
                JSONUtils::configureCompatibilityAdapters);
        handler.setMethodProvider(id -> "textDocument/signatureHelp");
        return handler;
    }

    private static SignatureHelp parse(String result) {
        var message = (ResponseMessage) handler().parseMessage("{\"jsonrpc\":\"2.0\",\"id\":\"1\",\"result\":" + result + "}");
        return (SignatureHelp) message.getResult();
    }

    @Test
    public void aNullActiveParameterIsNone() {
        var help = parse("{\"signatures\":[{\"label\":\"f(a, b)\",\"parameters\":[{\"label\":\"a\"},{\"label\":\"b\"}],"
                + "\"activeParameter\":null}],\"activeSignature\":0,\"activeParameter\":null}");
        assertEquals(Integer.valueOf(NO_ACTIVE_PARAMETER), help.getActiveParameter());
        assertEquals(Integer.valueOf(NO_ACTIVE_PARAMETER), help.getSignatures().get(0).getActiveParameter());
        assertEquals("the rest is read as before", List.of(new ParameterInformation("a"), new ParameterInformation("b")),
                help.getSignatures().get(0).getParameters());
    }

    @Test
    public void anAbsentActiveParameterIsStillNull() {
        var help = parse("{\"signatures\":[{\"label\":\"f(a)\",\"parameters\":[{\"label\":\"a\"}]}],\"activeSignature\":0}");
        assertNull(help.getActiveParameter());
        assertNull(help.getSignatures().get(0).getActiveParameter());
    }

    @Test
    public void anActiveParameterIsReadAsBefore() {
        var help = parse("{\"signatures\":[{\"label\":\"f(a, b)\",\"parameters\":[{\"label\":\"a\"},{\"label\":\"b\"}],"
                + "\"activeParameter\":1}],\"activeSignature\":0,\"activeParameter\":0}");
        assertEquals(Integer.valueOf(0), help.getActiveParameter());
        assertEquals(Integer.valueOf(1), help.getSignatures().get(0).getActiveParameter());
    }

    @Test
    public void minusOneAsANumberIsTheFirstParameterAsBefore() {
        var help = parse("{\"signatures\":[{\"label\":\"f(a, b)\",\"parameters\":[{\"label\":\"a\"},{\"label\":\"b\"}],"
                + "\"activeParameter\":-1}],\"activeSignature\":0,\"activeParameter\":-1}");
        assertEquals(Integer.valueOf(0), help.getActiveParameter());
        assertEquals(Integer.valueOf(0), help.getSignatures().get(0).getActiveParameter());
    }

    @Test
    public void noActiveParameterIsWrittenAsNull() {
        var signature = new SignatureInformation("f(a)");
        signature.setActiveParameter(NO_ACTIVE_PARAMETER);
        var help = new SignatureHelp(List.of(signature), 0, NO_ACTIVE_PARAMETER);
        var response = new ResponseMessage();
        response.setId("1");
        response.setResult(help);

        String json = handler().serialize(response);

        assertFalse(json, json.contains("-1"));
        var result = JsonParser.parseString(json).getAsJsonObject().getAsJsonObject("result");
        assertNoActiveParameter(json, result);
        var written = result.getAsJsonArray("signatures").get(0).getAsJsonObject();
        assertNoActiveParameter(json, written);
        assertFalse("the other nulls are left out, as before: " + json, written.has("documentation") || written.has("parameters"));
    }

    @Test
    public void theRetriggerRequestSendsBackNoActiveParameterAsNull() {
        var signature = new SignatureInformation("f(a)", (String) null, List.of(new ParameterInformation("a")));
        signature.setActiveParameter(NO_ACTIVE_PARAMETER);
        var context = new SignatureHelpContext(SignatureHelpTriggerKind.ContentChange, true);
        context.setActiveSignatureHelp(new SignatureHelp(List.of(signature), 0, 0));
        var params = new SignatureHelpParams(new TextDocumentIdentifier("file:///f.txt"), new Position(0, 2), context);
        var request = new RequestMessage();
        request.setId("2");
        request.setMethod("textDocument/signatureHelp");
        request.setParams(params);

        String json = handler().serialize(request);

        var sent = JsonParser.parseString(json).getAsJsonObject().getAsJsonObject("params").getAsJsonObject("context")
                .getAsJsonObject("activeSignatureHelp");
        assertEquals(json, 0, sent.get("activeParameter").getAsInt());
        assertNoActiveParameter(json, sent.getAsJsonArray("signatures").get(0).getAsJsonObject());
        assertFalse(json, sent.getAsJsonArray("signatures").get(0).getAsJsonObject().has("documentation"));
    }

    @Test
    public void anAbsentActiveParameterIsWrittenAsAbsent() {
        var help = new SignatureHelp(List.of(new SignatureInformation("f(a)")), 0, null);
        var response = new ResponseMessage();
        response.setId("1");
        response.setResult(help);

        String json = handler().serialize(response);

        var result = JsonParser.parseString(json).getAsJsonObject().getAsJsonObject("result");
        assertFalse(json, result.has("activeParameter"));
        assertFalse(json, result.getAsJsonArray("signatures").get(0).getAsJsonObject().has("activeParameter"));
    }

    private static void assertNoActiveParameter(String json, JsonObject object) {
        assertTrue("no active parameter is written as null: " + json,
                object.has("activeParameter") && object.get("activeParameter").isJsonNull());
    }
}
