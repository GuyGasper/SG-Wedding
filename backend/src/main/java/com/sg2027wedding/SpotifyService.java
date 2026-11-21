package com.sg2027wedding;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import static com.sg2027wedding.RsvpModels.*;

@Service
class SpotifyService {
    private final String clientId;
    private final String clientSecret;
    private final String accountsUrl;
    private final String apiUrl;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final JsonMapper json = JsonMapper.builder().build();
    private String accessToken;
    private Instant expires = Instant.EPOCH;

    SpotifyService(@Value("${app.spotify.client-id}") String clientId,
                   @Value("${app.spotify.client-secret}") String clientSecret,
                   @Value("${app.spotify.accounts-url:https://accounts.spotify.com}") String accountsUrl,
                   @Value("${app.spotify.api-url:https://api.spotify.com/v1}") String apiUrl) {
        this.clientId = clientId;
        this.clientSecret = clientSecret;
        this.accountsUrl = accountsUrl;
        this.apiUrl = apiUrl;
    }

    boolean available() { return !clientId.isBlank() && !clientSecret.isBlank(); }

    List<Song> search(String query) {
        String term = RsvpService.text(query, 100, "Song search");
        if (term.length() < 2) return List.of();
        if (!available()) throw unavailable();
        URI uri = URI.create(apiUrl + "/search?type=track&limit=8&market=US&q=" + URLEncoder.encode(term, StandardCharsets.UTF_8));
        for (int attempt = 0; attempt < 2; attempt++) {
            var response = send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(8))
                    .header("Authorization", "Bearer " + token()).GET().build());
            if (response.statusCode() == 401 && attempt == 0) {
                invalidate();
                continue;
            }
            if (response.statusCode() == 429) {
                throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Spotify is receiving too many searches. Please wait a moment and try again.");
            }
            if (response.statusCode() != 200) throw unavailable();
            try {
                JsonNode items = json.readTree(response.body()).path("tracks").path("items");
                if (!items.isArray()) throw unavailable();
                var songs = new ArrayList<Song>();
                for (JsonNode item : items) {
                    if (songs.size() == 8) break;
                    String id = item.path("id").asText("");
                    String title = item.path("name").asText("");
                    var artists = new ArrayList<String>();
                    for (JsonNode artist : item.path("artists")) {
                        String name = artist.path("name").asText("");
                        if (!name.isBlank()) artists.add(name);
                    }
                    String artistNames = String.join(", ", artists);
                    if (id.matches("[A-Za-z0-9]{22}") && !title.isBlank() && title.length() <= 300
                            && !artistNames.isBlank() && artistNames.length() <= 500) {
                        songs.add(Song.track(id, title, artistNames));
                    }
                }
                return List.copyOf(songs);
            } catch (ResponseStatusException error) {
                throw error;
            } catch (RuntimeException error) {
                throw unavailable();
            }
        }
        throw unavailable();
    }

    private synchronized String token() {
        if (accessToken != null && Instant.now().isBefore(expires)) return accessToken;
        String credentials = Base64.getEncoder().encodeToString((clientId + ":" + clientSecret).getBytes(StandardCharsets.UTF_8));
        var response = send(HttpRequest.newBuilder(URI.create(accountsUrl + "/api/token")).timeout(Duration.ofSeconds(8))
                .header("Authorization", "Basic " + credentials)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("grant_type=client_credentials")).build());
        if (response.statusCode() != 200) throw unavailable();
        try {
            JsonNode body = json.readTree(response.body());
            String token = body.path("access_token").asText("");
            long lifetime = body.path("expires_in").asLong(0);
            if (token.isBlank() || lifetime < 1) throw unavailable();
            accessToken = token;
            expires = Instant.now().plusSeconds(Math.max(0, lifetime - 30));
            return accessToken;
        } catch (RuntimeException error) {
            throw unavailable();
        }
    }

    private synchronized void invalidate() { accessToken = null; expires = Instant.EPOCH; }

    private HttpResponse<String> send(HttpRequest request) {
        try {
            return client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (IOException error) {
            throw unavailable();
        }
    }

    private ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                "Spotify search is temporarily unavailable. You can still save your RSVP and add songs later.");
    }
}
