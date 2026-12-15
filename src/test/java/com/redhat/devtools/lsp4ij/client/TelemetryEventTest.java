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
package com.redhat.devtools.lsp4ij.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.UsefulTestCase;
import com.intellij.testFramework.fixtures.IdeaTestFixtureFactory;
import com.redhat.devtools.lsp4ij.LanguageServerManager;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightTestFixture;
import com.redhat.devtools.lsp4ij.fixtures.LSPTestFixtureFactory;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.eclipse.lsp4j.ConfigurationItem;
import org.eclipse.lsp4j.ConfigurationParams;
import org.eclipse.lsp4j.services.LanguageClient;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * The {@code telemetry/event} notifications of a language server reach {@link LSPClientFeatures#handleTelemetryEvent},
 * through real JSON-RPC, one at a time, in their order, off the thread which reads the messages of the server, and with
 * their payload as the JSON which the server sent (#2248).
 */
public class TelemetryEventTest extends UsefulTestCase {

    private static final int TIMEOUT = 30;

    private LSPCodeInsightTestFixture fixture;
    private TelemetryServer definition;
    /** The payloads which the handler received, in their order. */
    private final BlockingQueue<JsonElement> received = new LinkedBlockingQueue<>();
    /** What the handler does with a payload before it records it: nothing, unless a test says otherwise. */
    private volatile Consumer<JsonElement> handler = payload -> { };

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        var builder = IdeaTestFixtureFactory.getFixtureFactory().createFixtureBuilder(getName());
        fixture = LSPTestFixtureFactory.getFixtureFactory().createCodeInsightFixture(builder.getFixture());
        fixture.setUp();
        definition = new TelemetryServer();
        LanguageServersRegistry.getInstance().addServerDefinition(fixture.getProject(), definition,
                List.of(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.telemetry"), null)));
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            try {
                if (fixture != null && definition != null) {
                    LanguageServersRegistry.getInstance().removeServerDefinition(fixture.getProject(), definition);
                }
            } finally {
                if (fixture != null) {
                    fixture.tearDown();
                }
            }
        } finally {
            super.tearDown();
        }
    }

    public void testTheEventsComeInTheirOrderWithTheirPayload() throws Exception {
        var server = start();

        for (int i = 1; i <= 3; i++) {
            server.telemetryEvent(Map.of("name", "event" + i, "properties", Map.of("count", 12)));
        }

        for (int i = 1; i <= 3; i++) {
            assertEquals("event" + i, name(next()));
        }
    }

    public void testTheNumbersOfThePayloadAreThoseWhichTheServerWrote() throws Exception {
        var server = start();

        // 2^53 + 1, which a Double can't hold
        server.telemetryEvent(Map.of("name", "numbers", "properties",
                Map.of("count", 12, "ratio", 0.25, "size", 9007199254740993L)));

        var properties = ((JsonObject) next()).getAsJsonObject("properties");
        assertEquals("12", properties.get("count").getAsString());
        assertEquals(12, properties.get("count").getAsInt());
        assertEquals(0.25, properties.get("ratio").getAsDouble());
        assertEquals(9007199254740993L, properties.get("size").getAsLong());
    }

    public void testAnArrayComesWhole() throws Exception {
        var server = start();

        server.telemetryEvent(List.of("a", Map.of("name", "b"), 3));

        var payload = (JsonArray) next();
        assertEquals(3, payload.size());
        assertEquals("a", payload.get(0).getAsString());
        assertEquals("b", name(payload.get(1)));
        assertEquals("3", payload.get(2).getAsString());
    }

    public void testASlowHandlerHoldsUpNoOtherMessageOfTheServer() throws Exception {
        var server = start();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        handler = payload -> {
            if ("slow".equals(name(payload))) {
                entered.countDown();
                await(release);
            }
        };

        server.telemetryEvent(Map.of("name", "slow"));
        server.telemetryEvent(Map.of("name", "next"));
        await(entered);
        // While the handler holds the first event, a request of the server is answered, and the next event waits
        var configuration = new ConfigurationItem();
        configuration.setSection("telemetry");
        server.configuration(new ConfigurationParams(List.of(configuration))).get(TIMEOUT, TimeUnit.SECONDS);
        assertTrue("The next event must wait for the one before it", received.isEmpty());
        release.countDown();

        assertEquals("slow", name(next()));
        assertEquals("next", name(next()));
    }

    public void testTheEventsBeyondTheLimitOfPendingEventsAreDropped() throws Exception {
        var server = start();
        var release = new CountDownLatch(1);
        handler = payload -> {
            if ("slow".equals(name(payload))) {
                await(release);
            }
        };

        // The handler holds the first event while the others wait, up to the limit, the first one included
        int limit = TelemetryEventQueue.MAX_PENDING_EVENTS;
        server.telemetryEvent(Map.of("name", "slow"));
        for (int i = 1; i < limit + 5; i++) {
            server.telemetryEvent(Map.of("name", "event" + i));
        }
        // Once the server's request is answered, the client has read every event before it
        var configuration = new ConfigurationItem();
        configuration.setSection("telemetry");
        server.configuration(new ConfigurationParams(List.of(configuration))).get(TIMEOUT, TimeUnit.SECONDS);
        release.countDown();

        assertEquals("slow", name(next()));
        for (int i = 1; i < limit; i++) {
            assertEquals("event" + i, name(next()));
        }
        // The events beyond the limit were dropped, and the next ones come again once the handler has caught up
        server.telemetryEvent(Map.of("name", "after"));
        assertEquals("after", name(next()));
    }

    public void testTheNextEventsComeAfterAHandlerThatThrows() throws Exception {
        var server = start();
        handler = payload -> {
            if ("failing".equals(name(payload))) {
                throw new IllegalStateException("The handler of an adopter failed");
            }
        };

        server.telemetryEvent(Map.of("name", "failing"));
        server.telemetryEvent(Map.of("name", "next"));

        assertEquals("next", name(next()));
    }

    public void testAnEventWithoutAPayloadOrWithAnEmptyOneDoesNotCome() throws Exception {
        var server = start();

        server.telemetryEvent(null);
        server.telemetryEvent(Map.of());
        server.telemetryEvent(List.of());
        server.telemetryEvent(Map.of("name", "next"));

        assertEquals("next", name(next()));
    }

    public void testAClientWhichOverridesTelemetryEventGetsThePayloadAsBefore() throws Exception {
        var overridden = new LinkedBlockingQueue<>();
        definition.overridden = overridden;
        var server = start();

        server.telemetryEvent(Map.of("name", "event", "properties", Map.of("count", 12)));

        // As LSP4J types the parameter of telemetryEvent(Object): a Map whose numbers are Doubles
        var payload = (Map<?, ?>) overridden.poll(TIMEOUT, TimeUnit.SECONDS);
        assertNotNull("Timed out waiting for a telemetry event", payload);
        assertEquals("event", payload.get("name"));
        assertEquals(12.0, ((Map<?, ?>) payload.get("properties")).get("count"));
        assertTrue("The hook isn't called when the client overrides telemetryEvent", received.isEmpty());
    }

    public void testTheEventsComeInTheirOrderAcrossARestartOfTheServer() throws Exception {
        var server = start();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        handler = payload -> {
            if ("before".equals(name(payload))) {
                entered.countDown();
                await(release);
            }
        };
        server.telemetryEvent(Map.of("name", "before"));
        await(entered);

        // The restart keeps the client features, and the event of the client before it is still handled
        wrapper().restart();
        waitUntil(() -> definition.getServer().getRemoteProxies().size() == 2, "the restarted server should connect");
        var restarted = start(1);
        restarted.telemetryEvent(Map.of("name", "after"));
        // Once the request of the restarted server is answered, its client has read the event before it, which waits
        // for the event of the client before the restart, rather than coming at the same time
        var configuration = new ConfigurationItem();
        configuration.setSection("telemetry");
        restarted.configuration(new ConfigurationParams(List.of(configuration))).get(TIMEOUT, TimeUnit.SECONDS);
        assertTrue("The event after the restart must wait for the one before it", received.isEmpty());
        release.countDown();

        assertEquals("before", name(next()));
        assertEquals("after", name(next()));
    }

    public void testAnEventQueuedWhenTheServerIsRemovedDoesNotCome() throws Exception {
        var server = start();
        var wrapper = wrapper();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        handler = payload -> {
            if ("slow".equals(name(payload))) {
                entered.countDown();
                await(release);
            }
        };
        server.telemetryEvent(Map.of("name", "slow"));
        server.telemetryEvent(Map.of("name", "queued"));
        await(entered);
        var configuration = new ConfigurationItem();
        configuration.setSection("telemetry");
        server.configuration(new ConfigurationParams(List.of(configuration))).get(TIMEOUT, TimeUnit.SECONDS);
        assertEquals("Both events must be queued", 2, wrapper.getTelemetryEvents().getPendingEvents());

        // The removal disposes the language server and its client features. Features were created before it, as the
        // definition creates some of its own to read their workspace folder strategy
        var removed = definition;
        int created = removed.createdFeatures.get();
        definition = null;
        LanguageServersRegistry.getInstance().removeServerDefinition(fixture.getProject(), removed);
        assertTrue(wrapper.isDisposed());
        release.countDown();

        waitUntil(() -> wrapper.getTelemetryEvents().getPendingEvents() == 0, "the queued events should be passed");
        assertEquals("slow", name(next()));
        assertTrue("The event queued before the removal must not come", received.isEmpty());
        assertEquals("No client features may be created for a removed language server",
                created, removed.createdFeatures.get());
    }

    /**
     * Starts the language server, and returns its proxy of the client, which sends the notifications of the server.
     */
    private @NotNull LanguageClient start() throws Exception {
        return start(0);
    }

    /**
     * Starts the language server, and returns the proxy of the client of its given connection, the first one 0, which
     * sends the notifications of the server.
     */
    private @NotNull LanguageClient start(int connection) throws Exception {
        LanguageServerManager.getInstance(fixture.getProject()).getLanguageServer(definition.getId())
                .get(TIMEOUT, TimeUnit.SECONDS);
        var proxies = definition.getServer().getRemoteProxies();
        assertEquals(connection + 1, proxies.size());
        return proxies.get(connection);
    }

    private @NotNull LanguageServerWrapper wrapper() {
        var features = definition.features;
        assertNotNull("The language server has no client features", features);
        return features.getServerWrapper();
    }

    private static void waitUntil(@NotNull BooleanSupplier condition, @NotNull String message) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT);
        while (!condition.getAsBoolean()) {
            assertTrue("Timed out: " + message, System.nanoTime() < deadline);
            Thread.sleep(10);
        }
    }

    /**
     * Returns the next payload which the handler received, in their order, or fails when none comes.
     */
    private @NotNull JsonElement next() throws InterruptedException {
        var payload = received.poll(TIMEOUT, TimeUnit.SECONDS);
        assertNotNull("Timed out waiting for a telemetry event", payload);
        return payload;
    }

    private static String name(@NotNull JsonElement payload) {
        return payload instanceof JsonObject event && event.has("name") ? event.get("name").getAsString() : null;
    }

    private static void await(@NotNull CountDownLatch latch) {
        try {
            assertTrue("Timed out waiting for the handler", latch.await(TIMEOUT, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    private class TelemetryServer extends MockLanguageServerDefinition {

        /** The payloads which a client that overrides telemetryEvent(Object) received, when a test makes one. */
        BlockingQueue<Object> overridden;
        /** The client features created last, and how many were created. */
        volatile LSPClientFeatures features;
        final AtomicInteger createdFeatures = new AtomicInteger();

        TelemetryServer() {
            super("telemetry-events", false);
        }

        @Override
        public @NotNull LanguageClientImpl createLanguageClient(@NotNull Project project) {
            var queue = overridden;
            if (queue == null) {
                return super.createLanguageClient(project);
            }
            return new LanguageClientImpl(project) {
                @Override
                public void telemetryEvent(Object object) {
                    queue.add(object);
                }
            };
        }

        @Override
        public @NotNull LSPClientFeatures createClientFeatures() {
            createdFeatures.incrementAndGet();
            var created = new LSPClientFeatures() {
                @Override
                public void handleTelemetryEvent(@NotNull JsonElement payload) {
                    handler.accept(payload);
                    received.add(payload);
                }
            };
            features = created;
            return created;
        }
    }
}
