package com.sg2027wedding;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class FeatureControllerTest {
    private static final String REGISTRY_URL = "https://www.theknot.com/us/test-couple-oct-2027/registry";

    @Test void disabledFlagDoesNotPublishTheConfiguredLink() {
        var response = new FeatureController(false, false, REGISTRY_URL).features();
        assertEquals("no-store", response.getHeaders().getCacheControl());
        assertFalse(response.getBody().registryUiEnabled());
        assertNull(response.getBody().registryUrl());
    }

    @Test void registryUrlIsIndependentOfTheRsvpFlag() {
        var features = new FeatureController(false, true, " " + REGISTRY_URL + " ").features().getBody();
        assertFalse(features.rsvpUiEnabled());
        assertTrue(features.registryUiEnabled());
        assertEquals(REGISTRY_URL, features.registryUrl());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "https://www.theknot.com/us/test-couple-oct-2027/registry",
            "https://theknot.com/us/test-couple-oct-2027/registry",
            "https://registry.theknot.com/test-registry/123"
    })
    void acceptsHttpsRegistryLinksOnTheKnot(String url) {
        assertEquals(url, new FeatureController(false, true, url).features().getBody().registryUrl());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "not a URL", "javascript:alert(1)",
            "http://www.theknot.com/us/test/registry", "https://www.theknot.com/",
            "https://www.theknot.com", "https://www.theknot.com.evil.example/us/test/registry",
            "https://evil.example/us/test/registry", "https://www.myregistry.com/test",
            "https://user:password@www.theknot.com/us/test/registry",
            "https://www.theknot.com:8080/us/test/registry", "//www.theknot.com/us/test/registry"})
    void missingOrInvalidLinksLeaveThePageUnconfigured(String url) {
        var features = new FeatureController(false, true, url).features().getBody();
        assertTrue(features.registryUiEnabled());
        assertNull(features.registryUrl());
    }
}
