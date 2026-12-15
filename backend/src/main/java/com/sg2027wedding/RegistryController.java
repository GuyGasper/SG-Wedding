package com.sg2027wedding;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
class RegistryController {
    private final RegistryService registry;
    private final boolean enabled;

    RegistryController(RegistryService registry, @Value("${app.features.registry-ui-enabled}") boolean enabled) {
        this.registry = registry;
        this.enabled = enabled;
    }

    @GetMapping("/api/registry/gifts")
    ResponseEntity<RegistryService.GiftList> gifts() {
        if (!enabled) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(registry.gifts());
    }
}
