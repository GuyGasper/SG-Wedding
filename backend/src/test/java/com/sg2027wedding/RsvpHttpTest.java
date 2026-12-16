package com.sg2027wedding;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class RsvpHttpTest {
    @Container static final PostgreSQLContainer database = new PostgreSQLContainer("postgres:16.15-bookworm")
            .withDatabaseName("sg_wedding").withUsername("postgres").withPassword("test-admin-only")
            .withInitScript("database-test-init.sql");
    static final AtomicInteger tokenCalls = new AtomicInteger();
    static final AtomicInteger searchCalls = new AtomicInteger();
    static final HttpServer spotify = spotifyStub();
    static final String CODE = "ABCD-EFGH-JKLM";
    static final String TRACK = "4uLU6hMCjMI75M1A2tKUQC";
    @Autowired JdbcTemplate jdbc;
    @LocalServerPort int port;
    final JsonMapper json = JsonMapper.builder().build();
    final HttpClient client = HttpClient.newHttpClient();
    UUID group, guy, sarah;

    static HttpServer spotifyStub() {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/api/token", exchange -> {
                tokenCalls.incrementAndGet();
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                boolean valid = exchange.getRequestMethod().equals("POST") && body.equals("grant_type=client_credentials")
                        && exchange.getRequestHeaders().getFirst("Authorization").equals("Basic " + Base64.getEncoder().encodeToString("test-client:test-secret".getBytes(StandardCharsets.UTF_8)));
                byte[] response = (valid ? "{\"access_token\":\"test-token\",\"expires_in\":3600}" : "{}").getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(valid ? 200 : 401, response.length); exchange.getResponseBody().write(response); exchange.close();
            });
            server.createContext("/v1/search", exchange -> {
                searchCalls.incrementAndGet();
                boolean valid = "Bearer test-token".equals(exchange.getRequestHeaders().getFirst("Authorization"));
                String query = exchange.getRequestURI().getQuery();
                int status = !valid ? 401 : query.contains("rate-limit") ? 429 : query.contains("unavailable") ? 503 : 200;
                byte[] response = (status == 200 ? "{\"tracks\":{\"items\":[{\"id\":\"" + TRACK + "\",\"name\":\"Dancing Queen\",\"artists\":[{\"name\":\"ABBA\"}]}]}}" : "{}").getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(status, response.length); exchange.getResponseBody().write(response); exchange.close();
            });
            server.start(); return server;
        } catch (Exception error) { throw new ExceptionInInitializerError(error); }
    }
    @AfterAll static void stopSpotify() { spotify.stop(0); }

    @DynamicPropertySource static void properties(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", database::getJdbcUrl);
        properties.add("spring.datasource.username", () -> "sg_wedding");
        properties.add("spring.datasource.password", () -> "local-wedding-only");
        properties.add("app.features.registry-ui-enabled", () -> "true");
        properties.add("app.registry.url", () -> "https://www.theknot.com/us/test-couple-oct-2027/registry");
        properties.add("app.spotify.client-id", () -> "test-client");
        properties.add("app.spotify.client-secret", () -> "test-secret");
        properties.add("app.spotify.accounts-url", () -> "http://127.0.0.1:" + spotify.getAddress().getPort());
        properties.add("app.spotify.api-url", () -> "http://127.0.0.1:" + spotify.getAddress().getPort() + "/v1");
    }
    @BeforeEach void guests() {
        jdbc.update("DELETE FROM wedding.invitee_groups");
        group = jdbc.queryForObject("INSERT INTO wedding.invitee_groups (label, invited_guest_count, invite_code_hash) VALUES (?, 2, ?) RETURNING id", UUID.class, "Gasper Family", InvitationCodes.hash(CODE));
        guy = jdbc.queryForObject("INSERT INTO wedding.invitees (invitee_group_id, full_name) VALUES (?, 'Guy Gasper') RETURNING id", UUID.class, group);
        sarah = jdbc.queryForObject("INSERT INTO wedding.invitees (invitee_group_id, full_name) VALUES (?, 'Sarah Eisenman') RETURNING id", UUID.class, group);
    }
    HttpResponse<String> request(String method, String path, Object body, String code) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path));
        if (code != null) builder.header("Authorization", "Bearer " + code);
        builder.header("Content-Type", "application/json");
        builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }
    Map<String,Object> payload(long revision) {
        var body = new HashMap<String,Object>();
        body.put("revision", revision);
        body.put("members", List.of(Map.of("inviteeId", guy, "welcomePartyAttending", true, "ceremonyReceptionAttending", false),
                Map.of("inviteeId", sarah, "welcomePartyAttending", false, "ceremonyReceptionAttending", true)));
        body.put("allergyDietaryNotes", "Sarah: vegetarian");
        body.put("requestedSongs", List.of(Map.of("id", TRACK, "title", "Dancing Queen", "artists", "ABBA", "spotifyUrl", "https://untrusted.example/")));
        return body;
    }
    JsonNode lookup() throws Exception {
        var response = request("POST", "/api/rsvp/lookup", Map.of("inviteCode", "abcd efgh jklm"), null);
        assertEquals(200, response.statusCode());
        assertEquals("no-store", response.headers().firstValue("Cache-Control").orElseThrow());
        assertFalse(response.body().contains("invite_code_hash"));
        assertFalse(response.body().contains(CODE));
        return json.readTree(response.body());
    }
    @Test void registryCanBeEnabledIndependentlyOfRsvpAndItsApi() throws Exception {
        assertFalse(json.readTree(request("GET", "/api/features", null, null).body()).get("rsvpUiEnabled").asBoolean());
        assertTrue(json.readTree(request("GET", "/api/features", null, null).body()).get("registryUiEnabled").asBoolean());
        assertEquals("https://www.theknot.com/us/test-couple-oct-2027/registry",
                json.readTree(request("GET", "/api/features", null, null).body()).get("registryUrl").asText());
        assertEquals(404, request("GET", "/api/registry/gifts", null, null).statusCode());
        JsonNode party = lookup();
        assertEquals("Gasper Family", party.get("label").asText());
        assertEquals(2, party.get("members").size());
        assertEquals(0, party.get("revision").asLong());
        assertFalse(party.get("submitted").asBoolean());
        assertTrue(party.get("spotifySearchAvailable").asBoolean());
    }
    @Test void unknownMissingAndMalformedCodesCannotReadOrWriteParties() throws Exception {
        for (String code : List.of("", "ZZZZ-ZZZZ-ZZZZ", "' OR 1=1 --", "ABCD-EFGH-JKLI")) {
            assertEquals(401, request("POST", "/api/rsvp/lookup", Map.of("inviteCode", code), null).statusCode());
            assertEquals(401, request("PUT", "/api/rsvp", payload(0), code).statusCode());
        }
        int searches = searchCalls.get();
        assertEquals(401, request("GET", "/api/rsvp/songs?query=ABBA", null, null).statusCode());
        assertEquals(searches, searchCalls.get());
        assertEquals(405, request("GET", "/api/rsvp/lookup?name=Gasper", null, null).statusCode());
    }
    @Test void savesAndUpdatesBothEventsAndSharedFieldsAtomically() throws Exception {
        var response = request("PUT", "/api/rsvp", payload(0), CODE);
        assertEquals(200, response.statusCode(), response.body());
        JsonNode saved = lookup();
        assertTrue(saved.get("submitted").asBoolean());
        assertEquals(1, saved.get("revision").asLong());
        assertEquals("Sarah: vegetarian", saved.get("allergyDietaryNotes").asText());
        assertTrue(saved.get("members").get(0).get("welcomePartyAttending").asBoolean());
        assertFalse(saved.get("members").get(0).get("ceremonyReceptionAttending").asBoolean());
        assertFalse(saved.get("members").get(1).get("welcomePartyAttending").asBoolean());
        assertTrue(saved.get("members").get(1).get("ceremonyReceptionAttending").asBoolean());
        assertEquals("https://open.spotify.com/track/" + TRACK, saved.get("requestedSongs").get(0).get("spotifyUrl").asText());
        var update = payload(1); update.put("requestedSongs", List.of()); update.put("allergyDietaryNotes", "Updated");
        assertEquals(200, request("PUT", "/api/rsvp", update, CODE).statusCode());
        assertEquals(2, lookup().get("revision").asLong());
        assertEquals(0, lookup().get("requestedSongs").size());
        assertEquals(409, request("PUT", "/api/rsvp", payload(1), CODE).statusCode());
        assertEquals("Updated", lookup().get("allergyDietaryNotes").asText());
    }
    @Test void requiresTheExactPartyAndExplicitChoicesWithoutPartialWrites() throws Exception {
        var invalid = payload(0);
        for (Object members : List.of(List.of(Map.of("inviteeId", guy, "welcomePartyAttending", true, "ceremonyReceptionAttending", true)),
                List.of(Map.of("inviteeId", guy, "welcomePartyAttending", true), Map.of("inviteeId", sarah, "welcomePartyAttending", true)),
                List.of(Map.of("inviteeId", UUID.randomUUID(), "welcomePartyAttending", true, "ceremonyReceptionAttending", true)))) {
            invalid.put("members", members);
            assertEquals(400, request("PUT", "/api/rsvp", invalid, CODE).statusCode());
        }
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM wedding.rsvps", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM wedding.rsvp_responses", Integer.class));
    }
    @Test void limitsNotesAndSongsAndPreservesLegacySongNotes() throws Exception {
        var body = payload(0); body.put("allergyDietaryNotes", "a".repeat(4001));
        assertEquals(400, request("PUT", "/api/rsvp", body, CODE).statusCode());
        body = payload(0); body.put("requestedSongs", Collections.nCopies(6, Map.of("id", TRACK, "title", "Song", "artists", "Artist")));
        assertEquals(400, request("PUT", "/api/rsvp", body, CODE).statusCode());
        body.put("requestedSongs", Collections.nCopies(2, Map.of("id", TRACK, "title", "Song", "artists", "Artist")));
        assertEquals(400, request("PUT", "/api/rsvp", body, CODE).statusCode());
        assertEquals(200, request("PUT", "/api/rsvp", payload(0), CODE).statusCode());
        jdbc.update("UPDATE wedding.rsvps SET song_requests = 'Our old request' WHERE invitee_group_id = ?", group);
        assertEquals(200, request("PUT", "/api/rsvp", payload(1), CODE).statusCode());
        assertEquals("Our old request", lookup().get("songRequests").asText());
    }
    @Test void searchesSpotifyServerSideAndCachesTheToken() throws Exception {
        var first = request("GET", "/api/rsvp/songs?query=ABBA", null, CODE);
        assertEquals(200, first.statusCode(), first.body());
        assertEquals("Dancing Queen", json.readTree(first.body()).get(0).get("title").asText());
        int tokens = tokenCalls.get();
        assertEquals(200, request("GET", "/api/rsvp/songs?query=Dancing", null, CODE).statusCode());
        assertEquals(tokens, tokenCalls.get());
        assertFalse(first.body().contains("test-token"));
        assertFalse(first.body().contains("test-secret"));
        assertEquals(429, request("GET", "/api/rsvp/songs?query=rate-limit", null, CODE).statusCode());
        assertEquals(503, request("GET", "/api/rsvp/songs?query=unavailable", null, CODE).statusCode());
        assertEquals(200, request("PUT", "/api/rsvp", payload(0), CODE).statusCode());
    }
    @Test void aRotatedCodeImmediatelyLosesAccess() throws Exception {
        lookup();
        jdbc.update("UPDATE wedding.invitee_groups SET invite_code_hash = ? WHERE id = ?", InvitationCodes.hash("2222-3333-4444"), group);
        assertEquals(401, request("POST", "/api/rsvp/lookup", Map.of("inviteCode", CODE), null).statusCode());
        assertEquals(401, request("PUT", "/api/rsvp", payload(0), CODE).statusCode());
    }

    @Test void concurrentSubmissionsCannotOverwriteEachOther() throws Exception {
        try (var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var ready = new java.util.concurrent.CountDownLatch(2);
            var start = new java.util.concurrent.CountDownLatch(1);
            java.util.concurrent.Callable<Integer> submit = () -> {
                ready.countDown(); start.await();
                return request("PUT", "/api/rsvp", payload(0), CODE).statusCode();
            };
            var first = executor.submit(submit); var second = executor.submit(submit);
            assertTrue(ready.await(5, java.util.concurrent.TimeUnit.SECONDS)); start.countDown();
            var statuses = new ArrayList<>(List.of(first.get(), second.get()));
            Collections.sort(statuses);
            assertEquals(List.of(200, 409), statuses);
            assertEquals(1, lookup().get("revision").asLong());
        }
    }
}
