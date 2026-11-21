package com.sg2027wedding;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class FeatureController {
    private final boolean rsvpUiEnabled;

    FeatureController(@Value("${app.features.rsvp-ui-enabled}") boolean rsvpUiEnabled) {
        this.rsvpUiEnabled = rsvpUiEnabled;
    }

    @GetMapping("/api/features")
    ResponseEntity<Features> features() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Features(rsvpUiEnabled));
    }

    record Features(boolean rsvpUiEnabled) {}
}
