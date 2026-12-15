package com.sg2027wedding;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class FeatureController {
    private final boolean rsvpUiEnabled;
    private final boolean registryUiEnabled;

    FeatureController(@Value("${app.features.rsvp-ui-enabled}") boolean rsvpUiEnabled,
                      @Value("${app.features.registry-ui-enabled}") boolean registryUiEnabled) {
        this.rsvpUiEnabled = rsvpUiEnabled;
        this.registryUiEnabled = registryUiEnabled;
    }

    @GetMapping("/api/features")
    ResponseEntity<Features> features() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Features(rsvpUiEnabled, registryUiEnabled));
    }

    record Features(boolean rsvpUiEnabled, boolean registryUiEnabled) {}
}
