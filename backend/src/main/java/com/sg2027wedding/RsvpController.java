package com.sg2027wedding;

import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import static com.sg2027wedding.RsvpModels.*;

@RestController
@RequestMapping("/api/rsvp")
class RsvpController {
    private final RsvpService rsvps;
    private final SpotifyService spotify;

    RsvpController(RsvpService rsvps, SpotifyService spotify) {
        this.rsvps = rsvps;
        this.spotify = spotify;
    }

    @PostMapping(value = "/lookup", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Party> lookup(@RequestBody LookupRequest request) {
        return privateResponse(rsvps.lookup(request == null ? null : request.inviteCode()));
    }

    @PutMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Party> save(@RequestHeader(value = "Authorization", required = false) String authorization, @RequestBody SaveRequest request) {
        return privateResponse(rsvps.save(code(authorization), request));
    }

    @GetMapping("/songs")
    ResponseEntity<List<Song>> songs(@RequestHeader(value = "Authorization", required = false) String authorization, @RequestParam String query) {
        rsvps.authenticate(code(authorization));
        return privateResponse(spotify.search(query));
    }

    private String code(String authorization) {
        if (authorization == null || !authorization.startsWith("Bearer ")) throw InvitationCodes.invalid();
        return authorization.substring(7);
    }

    private <T> ResponseEntity<T> privateResponse(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
