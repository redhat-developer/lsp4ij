/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc. and others.
 * This program is made available under the terms of the Eclipse Public License
 * v2.0 which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.internal;

import com.sun.source.tree.*;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreeScanner;
import com.sun.source.util.Trees;
import org.junit.jupiter.api.Test;

import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Checks literal bundle keys in production Java syntax, including static imports and conditional keys.
 * This is a source consistency check, not interprocedural data-flow analysis. The two known forwarding
 * helpers are described explicitly below. It does not infer a key returned by an arbitrary method.
 */
class UiTextBundleUsageTest {

    private static final Set<String> BUNDLES = Set.of("DAPBundle", "LanguageServerBundle");
    private static final Set<String> METHODS = Set.of("message", "messagePointer", "messageHtml",
            "messageHtmlPointer", "messageHtmlBody", "messageHtmlBodyPointer", "messagePlain", "messagePlainPointer");

    // These keys intentionally retain Markdown for MarkdownConverter, rather than the UI renderer.
    private static final Set<String> MARKDOWN = Set.of(
            "LanguageServerBundle:lsp.command.error.with.ls.content",
            "LanguageServerBundle:lsp.command.error.without.ls.content");

    // HTML without code is valid. Require a reason when introducing another such consumer.
    private static final Map<String, String> UNMARKED_HTML = Map.of(
            "LanguageServerBundle:server.installer.global.question.content", "Embeds separately rendered command fragments",
            "LanguageServerBundle:language.server.template.input.not.object", "Escapes a diagnostic without a code expression",
            "DAPBundle:dap.settings.editor.configuration.attach.port.missing", "Shares the HTML exception path of the other port errors",
            "DAPBundle:dap.settings.editor.configuration.parameters.own", "Shares the HTML comment of the own parameters with the named one",
            "DAPBundle:dap.settings.editor.configuration.parameters.own.named", "Escapes the names of the debug configuration and of its debug adapter",
            "DAPBundle:dap.session.adapter.closed", "Escapes the adapter name in the shared startup-failure renderer",
            "DAPBundle:dap.session.adapter.closed.unnamed", "Shares the startup-failure renderer, without a code expression");

    @Test
    void productionCallSitesUseTheRendererForMarkedPatterns() throws IOException {
        String configuredRoot = System.getProperty("lsp4ij.sourceRoot");
        assertNotNull(configuredRoot, "Set -Dlsp4ij.sourceRoot=<project>/src/main when running outside Gradle");
        Path root = Path.of(configuredRoot);
        Map<String, Properties> bundles = new HashMap<>();
        for (String name : BUNDLES) {
            Properties texts = new Properties();
            for (String suffix : List.of("", "_zh_CN")) {
                try (var reader = Files.newBufferedReader(root.resolve("resources/messages/" + name + suffix + ".properties"))) {
                    Properties localized = new Properties();
                    localized.load(reader);
                    // The marker-pair test separately verifies matching segments across locales.
                    localized.forEach((key, value) -> {
                        if (!texts.containsKey(key) || value.toString().contains("`")) texts.put(key, value);
                    });
                }
            }
            bundles.put(name, texts);
        }

        // IntelliJ replaces the system classloader. Resolve the compiler service from
        // the boot module layer rather than through that classloader.
        var compiler = ServiceLoader.load(ModuleLayer.boot(), JavaCompiler.class).findFirst().orElse(null);
        assertNotNull(compiler, "This source check requires a JDK with the jdk.compiler module");
        List<Call> calls = new ArrayList<>();
        try (var manager = compiler.getStandardFileManager(null, Locale.ROOT, StandardCharsets.UTF_8);
             var paths = Files.walk(root.resolve("java"))) {
            var files = manager.getJavaFileObjectsFromPaths(paths.filter(p -> p.toString().endsWith(".java")).toList());
            var task = (JavacTask) compiler.getTask(null, manager, null, List.of("-proc:none"), null, files);
            var trees = Trees.instance(task);
            for (var unit : task.parse()) {
                Map<String, String> imports = new HashMap<>();
                for (var entry : unit.getImports()) {
                    if (entry.isStatic()) {
                        String name = entry.getQualifiedIdentifier().toString();
                        for (String bundle : BUNDLES) {
                            for (String method : METHODS) {
                                if (name.endsWith("." + bundle + "." + method)
                                        || name.endsWith("." + bundle + ".*")) imports.put(method, bundle);
                            }
                        }
                    }
                }
                new TreeScanner<Void, Void>() {
                    @Override
                    public Void visitMethodInvocation(MethodInvocationTree invocation, Void unused) {
                        String select = invocation.getMethodSelect().toString();
                        int dot = select.lastIndexOf('.');
                        String method = select.substring(dot + 1);
                        String owner = dot < 0 ? imports.get(method) : select.substring(0, dot);
                        if (owner != null && owner.contains(".")) owner = owner.substring(owner.lastIndexOf('.') + 1);
                        String bundle = owner != null && BUNDLES.contains(owner) ? owner : null;

                        // DAPDebugProcess creates both plain and HTML messages from its first argument.
                        if (select.equals("StartFailureMessage.localized")
                                && unit.getSourceFile().isNameCompatible("DAPDebugProcess", JavaFileObject.Kind.SOURCE)) {
                            bundle = "DAPBundle";
                            method = "messageHtmlBody";
                        }
                        // DebugSessionPanel passes its first argument to messageHtmlBody inside this helper.
                        if (select.equals("createParametersSource")
                                && unit.getSourceFile().isNameCompatible("DebugSessionPanel", JavaFileObject.Kind.SOURCE)) {
                            bundle = "DAPBundle";
                            method = "messageHtmlBody";
                        }
                        if (bundle != null && METHODS.contains(method) && !invocation.getArguments().isEmpty()) {
                            String selectedBundle = bundle;
                            String selectedMethod = method;
                            long line = unit.getLineMap().getLineNumber(trees.getSourcePositions().getStartPosition(unit, invocation));
                            collectKeys(invocation.getArguments().getFirst(), key -> calls.add(new Call(
                                    selectedBundle, selectedMethod, key, unit.getSourceFile().getName() + ":" + line)));
                        }
                        return super.visitMethodInvocation(invocation, unused);
                    }
                }.scan(unit, null);
            }
        }

        List<String> problems = new ArrayList<>();
        Set<String> rendered = new HashSet<>();
        Set<String> markdownUsed = new HashSet<>();
        Set<String> unmarkedUsed = new HashSet<>();
        for (Call call : calls) {
            String id = call.bundle + ":" + call.key;
            String pattern = bundles.get(call.bundle).getProperty(call.key);
            if (pattern == null) {
                problems.add(call.location + " has an unknown key: " + id);
                continue;
            }
            boolean marked = pattern.contains("`");
            boolean raw = call.method.equals("message") || call.method.equals("messagePointer");
            if (raw && marked) {
                if (MARKDOWN.contains(id)) markdownUsed.add(id);
                else problems.add(call.location + " uses " + call.method + " for marked text " + id);
            } else if (!raw) {
                rendered.add(id);
                if (!marked && call.method.startsWith("messageHtml")) {
                    if (UNMARKED_HTML.containsKey(id)) unmarkedUsed.add(id);
                    else problems.add(call.location + " renders unmarked HTML without a documented reason: " + id);
                }
                if (!marked && call.method.startsWith("messagePlain")) {
                    problems.add(call.location + " unnecessarily strips markers from unmarked text: " + id);
                }
            }
        }
        bundles.forEach((bundle, texts) -> texts.forEach((key, value) -> {
            String id = bundle + ":" + key;
            if (value.toString().contains("`") && !rendered.contains(id) && !MARKDOWN.contains(id)) {
                problems.add("No checked rendering call for marked key " + id + "; inspect any dynamic-key helper");
            }
        }));
        assertEquals(MARKDOWN, markdownUsed, "Remove obsolete Markdown exceptions");
        assertEquals(UNMARKED_HTML.keySet(), unmarkedUsed, "Remove obsolete unmarked-HTML exceptions");
        assertTrue(problems.isEmpty(), String.join("\n", problems));
    }

    private static void collectKeys(ExpressionTree expression, Consumer<String> consumer) {
        if (expression instanceof LiteralTree literal && literal.getValue() instanceof String key) consumer.accept(key);
        else if (expression instanceof ConditionalExpressionTree conditional) {
            collectKeys(conditional.getTrueExpression(), consumer);
            collectKeys(conditional.getFalseExpression(), consumer);
        } else if (expression instanceof ParenthesizedTree parentheses) collectKeys(parentheses.getExpression(), consumer);
    }

    private record Call(String bundle, String method, String key, String location) { }
}
