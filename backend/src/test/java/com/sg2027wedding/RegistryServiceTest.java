package com.sg2027wedding;

import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class RegistryServiceTest {
    static final String DATA = """
        {"gifts":[
          {"title":"Dinnerware set","imageUrl":"https://images.example/gift.jpg","websiteDisplayName":"Crate & Barrel",
           "price":120,"salePrice":99.5,"currencyCode":"USD","desired":3,"received":1,"isPurchased":false,"isFavorite":true,
           "giftPurchaseUrl":"https://www.myregistry.com/Visitors/Gift/Example"},
          {"title":"Group gift","desired":1,"received":0,"isPurchased":true},
          {"title":"Sold out","isPurchased":false,"isUnavailable":true},
          {"title":"Unknown status","imageUrl":"javascript:alert(1)","giftPurchaseUrl":"https://store.example/checkout"}
          ,{"title":"Partially funded group gift","isPurchased":false,"isPurchasedPartially":true,"received":0,"desired":1}
        ],"cashGifts":[{"title":"Honeymoon","purchasedAmount":150,"amountLimit":1000,"currencyCode":"USD",
           "contributeUrl":"https://www.myregistry.com/Visitors/Cash/Example"}],
        "linkRegistries":[{"privateField":"not-for-our-client"}],"ownerEmail":"private@example.com"}
        """;
    final JsonMapper json = JsonMapper.builder().build();
    final MutableClock clock = new MutableClock();
    final AtomicInteger initCalls = new AtomicInteger(), giftCalls = new AtomicInteger(), totalCalls = new AtomicInteger();
    final AtomicBoolean failure = new AtomicBoolean(), sse = new AtomicBoolean(), malformed = new AtomicBoolean();
    final List<String> problems = new CopyOnWriteArrayList<>();
    HttpServer server;
    RegistryService service;

    @BeforeEach void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/mcp", exchange -> {
            totalCalls.incrementAndGet();
            try {
                if (!exchange.getRequestMethod().equals("POST")) problems.add("Expected POST");
                JsonNode payload = json.readTree(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                String method = payload.path("method").asText();
                if (!method.equals("initialize") && !"test-session".equals(exchange.getRequestHeaders().getFirst("Mcp-Session-Id"))) problems.add("Missing session");
                if (!method.equals("initialize") && !"2025-11-25".equals(exchange.getRequestHeaders().getFirst("MCP-Protocol-Version"))) problems.add("Missing protocol version");
                if (failure.get()) { exchange.sendResponseHeaders(503, -1); return; }
                if (method.equals("notifications/initialized")) { exchange.sendResponseHeaders(202, -1); return; }
                Object result;
                if (method.equals("initialize")) {
                    initCalls.incrementAndGet();
                    exchange.getResponseHeaders().set("Mcp-Session-Id", "test-session");
                    result = Map.of("protocolVersion", "2025-11-25");
                } else {
                    giftCalls.incrementAndGet();
                    if (!method.equals("tools/call") || !payload.path("params").path("name").asText().equals("list_gifts_registry")
                            || payload.path("params").path("arguments").path("registryId").asLong() != 5848991) problems.add("Unexpected tool or registry");
                    result = Map.of("isError", false, "structuredContent", Map.of("data", malformed.get() ? Map.of() : json.readTree(DATA)));
                }
                String body = json.writerWithDefaultPrettyPrinter().writeValueAsString(Map.of("jsonrpc", "2.0", "id", payload.path("id").asInt(), "result", result));
                if (sse.get()) body = ": ping\n\nevent: message\ndata: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/message\"}\n\nevent: message\ndata: " + body.replace("\n", "\ndata: ") + "\n\n";
                byte[] response = body.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", sse.get() ? "text/event-stream" : "application/json");
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
            } catch (Exception error) { problems.add(error.toString()); }
            finally { exchange.close(); }
        });
        server.start();
        service = new RegistryService(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/mcp"), 5848991, clock);
    }

    @AfterEach void stop() { server.stop(0); assertEquals(List.of(), problems); }

    @Test void readsProviderFieldsAndKeepsPurchasesOnMyRegistry() {
        var result = service.gifts();
        assertEquals(5, result.gifts().size());
        var partial = result.gifts().getFirst();
        assertEquals("PARTIALLY_PURCHASED", partial.status());
        assertEquals(1, partial.received()); assertEquals(3, partial.desired());
        assertEquals("99.5", partial.price().toPlainString());
        assertTrue(partial.favorite());
        assertEquals("https://www.myregistry.com/Visitors/Gift/Example", partial.purchaseUrl());
        // Group gifts can be fully purchased while received is still zero.
        assertEquals("PURCHASED", result.gifts().get(1).status());
        assertEquals("UNAVAILABLE", result.gifts().get(2).status());
        assertEquals("UNKNOWN", result.gifts().get(3).status());
        assertEquals("PARTIALLY_PURCHASED", result.gifts().get(4).status());
        assertNull(result.gifts().get(3).imageUrl());
        assertEquals(RegistryService.REGISTRY_URL, result.gifts().get(3).purchaseUrl());
        assertEquals(1, result.cashGifts().size()); assertEquals(1, result.linkedRegistryCount());
        assertFalse(json.writeValueAsString(result).contains("private@example.com"));
        assertFalse(json.writeValueAsString(result).contains("not-for-our-client"));
        assertFalse(result.stale()); assertEquals(60, result.refreshAfterSeconds());
    }

    @Test void handlesMultilineSseAndIgnoresUnrelatedEvents() {
        sse.set(true);
        assertEquals(5, service.gifts().gifts().size());
        assertEquals(1, giftCalls.get());
    }

    @Test void simultaneousVisitorsShareCacheAndRefreshAfterOneMinute() throws Exception {
        try (var executor = Executors.newFixedThreadPool(8)) {
            List<Callable<RegistryService.GiftList>> calls = new ArrayList<>();
            for (int i = 0; i < 20; i++) calls.add(service::gifts);
            for (var result : executor.invokeAll(calls)) assertFalse(result.get().stale());
        }
        assertEquals(1, initCalls.get()); assertEquals(1, giftCalls.get());
        clock.advance(59); service.gifts(); assertEquals(1, giftCalls.get());
        clock.advance(1); service.gifts(); assertEquals(2, giftCalls.get());
    }

    @Test void failedRefreshRetainsTimestampAndMarksDataStaleWithBoundedRetry() {
        var original = service.gifts();
        failure.set(true); clock.advance(60);
        var result = service.gifts();
        assertTrue(result.stale()); assertEquals(original.checkedAt(), result.checkedAt());
        int requests = totalCalls.get();
        service.gifts(); assertEquals(requests, totalCalls.get());
        clock.advance(15); assertTrue(service.gifts().stale()); assertTrue(totalCalls.get() > requests);
        clock.advance(900);
        assertEquals(503, assertThrows(ResponseStatusException.class, service::gifts).getStatusCode().value());
    }

    @Test void failedInitialLoadIsNotMisrepresentedAsEmptyAndRetriesBackOff() {
        failure.set(true);
        assertThrows(ResponseStatusException.class, service::gifts);
        int requests = totalCalls.get();
        assertThrows(ResponseStatusException.class, service::gifts);
        assertEquals(requests, totalCalls.get());
        failure.set(false); clock.advance(15);
        assertEquals(5, service.gifts().gifts().size());
    }

    @Test void missingGiftArraysAreAnOutageRatherThanAnEmptyList() {
        malformed.set(true);
        assertThrows(ResponseStatusException.class, service::gifts);
    }

    @Test void httpEndpointIsReadOnlyAndDisabledFlagMakesNoProviderRequests() throws Exception {
        var disabled = MockMvcBuilders.standaloneSetup(new RegistryController(service, false)).build();
        disabled.perform(get("/api/registry/gifts")).andExpect(status().isNotFound());
        assertEquals(0, totalCalls.get());
        var enabled = MockMvcBuilders.standaloneSetup(new RegistryController(service, true)).build();
        enabled.perform(get("/api/registry/gifts")).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.gifts[1].status").value("PURCHASED"))
                .andExpect(jsonPath("$.checkedAt").exists());
        enabled.perform(post("/api/registry/gifts")).andExpect(status().isMethodNotAllowed());
    }

    static class MutableClock extends Clock {
        private Instant now = Instant.parse("2026-12-15T12:00:00Z");
        void advance(long seconds) { now = now.plusSeconds(seconds); }
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId zone) { return this; }
        public Instant instant() { return now; }
    }
}
