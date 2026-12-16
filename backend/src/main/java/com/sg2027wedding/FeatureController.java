package com.sg2027wedding;

import java.net.URI;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class FeatureController {
    private final boolean rsvpUiEnabled;
    private final boolean registryUiEnabled;
    private final String registryUrl;

    FeatureController(@Value("${app.features.rsvp-ui-enabled}") boolean rsvpUiEnabled,
                      @Value("${app.features.registry-ui-enabled}") boolean registryUiEnabled,
                      @Value("${app.registry.url:}") String registryUrl) {
        this.rsvpUiEnabled = rsvpUiEnabled;
        this.registryUiEnabled = registryUiEnabled;
        this.registryUrl = publicRegistryUrl(registryUrl);
    }

    @GetMapping("/api/features")
    ResponseEntity<Features> features() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new Features(rsvpUiEnabled, registryUiEnabled, registryUiEnabled ? registryUrl : null));
    }

    private static String publicRegistryUrl(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            URI url = URI.create(value.strip());
            if (!"https".equalsIgnoreCase(url.getScheme()) || url.getHost() == null
                    || !Set.of("theknot.com", "www.theknot.com", "registry.theknot.com").contains(url.getHost().toLowerCase(java.util.Locale.ROOT))
                    || url.getRawUserInfo() != null || (url.getPort() != -1 && url.getPort() != 443)
                    || url.getRawPath() == null || url.getRawPath().length() <= 1) return null;
            return url.toASCIIString();
        } catch (IllegalArgumentException invalidUrl) {
            return null;
        }
    }

    record Features(boolean rsvpUiEnabled, boolean registryUiEnabled, String registryUrl) {}
}
