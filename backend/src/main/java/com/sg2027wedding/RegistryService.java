package com.sg2027wedding;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Service
class RegistryService {
    static final String REGISTRY_URL = "https://www.myregistry.com/wedding-registry/guy-gasper-and-sarah-eisenman-wauwatosa-wi/5848991";
    static final Duration CACHE_TTL = Duration.ofMinutes(1);
    private static final Duration MAX_STALE = Duration.ofMinutes(15);
    private static final Duration FAILURE_BACKOFF = Duration.ofSeconds(15);
    private final URI endpoint;
    private final long registryId;
    private final Clock clock;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final JsonMapper json = JsonMapper.builder().build();
    private GiftList cached;
    private Instant nextAttempt = Instant.EPOCH;

    @Autowired
    RegistryService(@Value("${app.registry.mcp-url:https://mcp.myregistry.com/mcp/v2}") String endpoint,
                    @Value("${app.registry.id:5848991}") long registryId) {
        this(URI.create(endpoint), registryId, Clock.systemUTC());
    }

    RegistryService(URI endpoint, long registryId, Clock clock) {
        this.endpoint = endpoint;
        this.registryId = registryId;
        this.clock = clock;
    }

    // One refresh per instance even when many guests arrive together. Failed calls also back off.
    synchronized GiftList gifts() {
        Instant now = clock.instant();
        if (now.isBefore(nextAttempt)) return existing(now);
        try {
            var session = new McpSession();
            JsonNode initialized = session.call("initialize", Map.of(
                    "protocolVersion", "2025-11-25", "capabilities", Map.of(),
                    "clientInfo", Map.of("name", "sg-wedding", "version", "0.1.0")), 1);
            if (!initialized.path("protocolVersion").asText().equals("2025-11-25")) throw unavailable();
            session.call("notifications/initialized", Map.of(), null);
            JsonNode result = session.call("tools/call", Map.of("name", "list_gifts_registry",
                    "arguments", Map.of("registryId", registryId)), 2);
            JsonNode data = result.path("structuredContent").path("data");
            if (!data.path("gifts").isArray() || !data.path("cashGifts").isArray()
                    || !data.path("linkRegistries").isArray()) throw unavailable();
            var gifts = new ArrayList<Gift>();
            for (JsonNode item : data.path("gifts")) gifts.add(gift(item, gifts.size()));
            var cash = new ArrayList<CashGift>();
            for (JsonNode item : data.path("cashGifts")) {
                cash.add(new CashGift("cash-" + cash.size(), text(item, "title", "Cash gift"),
                        money(item, "purchasedAmount"), money(item, "amountLimit"), currency(item),
                        purchaseUrl(item.path("contributeUrl").asText(""))));
            }
            Instant checkedAt = clock.instant();
            cached = new GiftList(List.copyOf(gifts), List.copyOf(cash), data.path("linkRegistries").size(),
                    REGISTRY_URL, checkedAt, false, 60);
            nextAttempt = checkedAt.plus(CACHE_TTL);
            return cached;
        } catch (RuntimeException error) {
            nextAttempt = clock.instant().plus(FAILURE_BACKOFF);
            return existing(clock.instant());
        }
    }

    private GiftList existing(Instant now) {
        if (cached == null || !now.isBefore(cached.checkedAt().plus(MAX_STALE))) throw unavailable();
        return new GiftList(cached.gifts(), cached.cashGifts(), cached.linkedRegistryCount(), cached.registryUrl(),
                cached.checkedAt(), !now.isBefore(cached.checkedAt().plus(CACHE_TTL)), 60);
    }

    private Gift gift(JsonNode item, int index) {
        if (!item.isObject()) throw unavailable();
        Integer received = count(item, "received", 0);
        Integer desired = count(item, "desired", 1);
        // The provider computes isPurchased using contribution amounts for group gifts.
        // Do not infer full purchase from received/desired, or assume a missing flag means available.
        JsonNode purchased = item.path("isPurchased");
        JsonNode partiallyPurchased = item.path("isPurchasedPartially");
        boolean partial = partiallyPurchased.isBoolean() ? partiallyPurchased.asBoolean() : received != null && received > 0;
        String status = purchased.isBoolean() && purchased.asBoolean() ? "PURCHASED"
                : item.path("isUnavailable").asBoolean(false) ? "UNAVAILABLE"
                : !purchased.isBoolean() ? "UNKNOWN"
                : partial ? "PARTIALLY_PURCHASED" : "AVAILABLE";
        BigDecimal price = money(item, "salePrice");
        if (price == null) price = money(item, "price");
        String store = text(item, "websiteDisplayName", "");
        if (store.equalsIgnoreCase("Not Provided")) store = "";
        String id = item.path("giftId").asText("");
        if (!id.matches("[0-9]{1,20}")) id = Integer.toString(index);
        return new Gift("gift-" + id, text(item, "title", "Gift"), store,
                httpsUrl(item.path("imageUrl").asText("")), price, currency(item), desired, received, status,
                purchaseUrl(item.path("giftPurchaseUrl").asText("")), item.path("isFavorite").asBoolean(false));
    }

    private static String text(JsonNode item, String field, String fallback) {
        String value = item.path(field).asText("").strip();
        return value.isBlank() ? fallback : value.substring(0, Math.min(value.length(), 500));
    }

    private static Integer count(JsonNode item, String field, int minimum) {
        JsonNode value = item.path(field);
        if (value.isMissingNode() || value.isNull()) return null;
        try { return Math.max(minimum, Integer.parseInt(value.asText())); }
        catch (NumberFormatException error) { return null; }
    }

    private static BigDecimal money(JsonNode item, String field) {
        try {
            BigDecimal value = new BigDecimal(item.path(field).asText(""));
            return value.signum() >= 0 && value.compareTo(new BigDecimal("1000000000")) < 0 ? value : null;
        } catch (NumberFormatException error) { return null; }
    }

    private static String currency(JsonNode item) {
        String code = item.path("currencyCode").asText("USD");
        return code.matches("[A-Z]{3}") ? code : "USD";
    }

    private static String httpsUrl(String value) {
        try {
            URI uri = URI.create(value);
            return value.length() <= 4000 && "https".equalsIgnoreCase(uri.getScheme())
                    && uri.getHost() != null && uri.getUserInfo() == null && (uri.getPort() == -1 || uri.getPort() == 443)
                    ? uri.toASCIIString() : null;
        } catch (IllegalArgumentException error) { return null; }
    }

    private static String purchaseUrl(String value) {
        String safe = httpsUrl(value);
        if (safe == null) return REGISTRY_URL;
        String host = URI.create(safe).getHost();
        return host.equalsIgnoreCase("www.myregistry.com") || host.equalsIgnoreCase("myregistry.com") ? safe : REGISTRY_URL;
    }

    private final class McpSession {
        private String sessionId;

        JsonNode call(String method, Map<String, ?> params, Integer id) {
            var payload = new HashMap<String, Object>();
            payload.put("jsonrpc", "2.0"); payload.put("method", method); payload.put("params", params);
            if (id != null) payload.put("id", id);
            var request = HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(6))
                    .header("Content-Type", "application/json").header("Accept", "application/json, text/event-stream");
            if (sessionId != null) request.header("Mcp-Session-Id", sessionId);
            if (!method.equals("initialize")) request.header("MCP-Protocol-Version", "2025-11-25");
            try {
                var response = client.send(request.POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload))).build(),
                        HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() != 200 && response.statusCode() != 202) throw unavailable();
                response.headers().firstValue("Mcp-Session-Id").ifPresent(value -> sessionId = value);
                if (id == null) return null;
                String body = response.body();
                if (body.length() > 2_000_000) throw unavailable();
                JsonNode rpc = response.headers().firstValue("Content-Type").orElse("").startsWith("text/event-stream")
                        ? eventResult(body, id) : json.readTree(body);
                if (!rpc.path("jsonrpc").asText().equals("2.0") || rpc.path("id").asInt(-1) != id
                        || rpc.has("error") || !rpc.path("result").isObject()
                        || rpc.path("result").path("isError").asBoolean(false)) throw unavailable();
                return rpc.path("result");
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt(); throw unavailable();
            } catch (IOException error) { throw unavailable(); }
        }

        private JsonNode eventResult(String body, int id) {
            StringBuilder data = new StringBuilder();
            for (String line : (body + "\n\n").split("\\r?\\n", -1)) {
                if (line.startsWith("data:")) data.append(line.substring(5).stripLeading()).append('\n');
                if (line.isEmpty() && !data.isEmpty()) {
                    JsonNode event = json.readTree(data.toString());
                    if (event.path("id").asInt(-1) == id) return event;
                    data.setLength(0);
                }
            }
            throw unavailable();
        }
    }

    private static ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "The gift list is temporarily unavailable. Please view it on MyRegistry.");
    }

    record Gift(String id, String title, String store, String imageUrl, BigDecimal price, String currency,
                Integer desired, Integer received, String status, String purchaseUrl, boolean favorite) {}
    record CashGift(String id, String title, BigDecimal purchasedAmount, BigDecimal amountLimit, String currency, String contributeUrl) {}
    record GiftList(List<Gift> gifts, List<CashGift> cashGifts, int linkedRegistryCount, String registryUrl,
                    Instant checkedAt, boolean stale, int refreshAfterSeconds) {}
}
