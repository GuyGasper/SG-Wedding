# Registry page and feature flag

The `/registry` page displays Guy and Sarah's public MyRegistry gifts directly in
the site, with search, an available-gifts filter, purchase status, and links through
MyRegistry's purchase assistant:

https://www.myregistry.com/wedding-registry/guy-gasper-and-sarah-eisenman-wauwatosa-wi/5848991

Manage gifts and connected store registries in the MyRegistry account. Product
purchase links come from the provider's `giftPurchaseUrl`; contributions use
`contributeUrl`. Only HTTPS links to MyRegistry are accepted for these actions;
missing or unexpected URLs fall back to the public registry. Purchases open in a
new tab so guests can complete MyRegistry's tracking prompts.

The public page blocks iframes (`X-Frame-Options: SAMEORIGIN`). This integration
uses the [official MCP API](https://developers.myregistry.com/reference/myregistry-mcp-api-guide)
instead, without proxying HTML or changing browser protections.

## API and access

`GET /api/registry/gifts` reads the fixed configured registry (default `5848991`).
The Java backend uses `https://mcp.myregistry.com/mcp/v2`, initializes a session,
and calls only `list_gifts_registry` with the integer `registryId`. Both JSON and
SSE responses are supported. The live tool schema uses `registryId`, even though
the guide's older examples use `registry_id`.

Public reads need no owner credentials. The app stores no owner access token and
does not expose a generic MCP proxy, account-management tools, or write methods.
It returns only card fields; owner metadata, shipping details, and raw upstream
responses are excluded. Cash gifts appear as contribution cards. Linked store
registries are identified with a link to the full MyRegistry list rather than
inventing item-level details for them.

## Purchase status and update timing

- Full purchase uses MyRegistry's `isPurchased` flag. Group gifts can be fully
  funded while `received` is still zero, so quantities alone must not determine it.
- Partial purchase uses `isPurchasedPartially`; received counts are a fallback
  when that flag is absent. `desired` and `received` provide the quantity label.
- Missing full-purchase status is shown as unknown, not assumed available.
- Cash contributions display amounts and an open contribution action, following
  the provider widget. They are not treated as unit-count product gifts.
- The backend shares one cached snapshot across concurrent requests for 60 seconds
  per running instance. The browser checks once a minute while visible and when
  guests return to the page, and offers a Refresh gifts button. That button obeys
  the same server cache to avoid flooding the provider.
- After MyRegistry records an update, normal cache/poll timing can add roughly
  two minutes before an already-open page reflects it. `checkedAt` is our last
  successful API read, not the time a purchase happened or a store last synced.
- If refresh fails, the backend can return the last snapshot for up to 15 minutes
  with `stale: true`, retaining the original timestamp. Retries back off for 15
  seconds. Older snapshots or initial failures return 503. A browser that already
  has a list retains it with an explicit warning and a link to check MyRegistry.

MyRegistry remains the source of truth; this site does not reserve or mark gifts
as purchased. Its [purchase help](https://customercare.myregistry.com/en/support/solutions/articles/48000786147-can-items-be-purchased-from-a-different-store-than-the-one-listed-in-the-registry-or-from-a-local-sto)
explains that guest confirmation marks ordinary gifts purchased, while synced
store gifts reflect the store registry's recorded purchase. Its
[sync help](https://customercare.myregistry.com/en/support/solutions/articles/48000775613-what-happens-if-i-add-more-items-to-my-synced-store-registry-)
confirms automatic sync and an account-side Update & Re-Sync action, but does not
promise a universal refresh interval. We cannot guarantee real-time purchase
status or prevent simultaneous purchases before MyRegistry records them.

## Visibility

`REGISTRY_UI_ENABLED` defaults to `false` on the API, independently of
`RSVP_UI_ENABLED`. `/api/features` exposes the runtime `registryUiEnabled` boolean.
The frontend shows the Registry navigation entry, page, and FAQ link only when
the boolean is explicitly true. Disabled, absent, or failed feature configuration
redirects direct `/registry` visits home. The gifts endpoint also returns 404
without contacting MyRegistry when the flag is off. No gift content is loaded
while the feature is disabled.

Keep this flag disabled in production until the gift list is ready. The registry
URL itself is public at MyRegistry; the flag controls this site's presentation.

## Local preview

From the repo root in WSL:

```sh
RSVP_UI_ENABLED=true REGISTRY_UI_ENABLED=true docker compose \
  -f compose.yaml -f compose.ci.yaml -f compose.local.yaml up --build -d
```

Open http://127.0.0.1:8088/registry. Set `REGISTRY_UI_ENABLED=false` in the same
command to hide the page again. Leave both UI flags false when running the full
CI browser suite; feature-specific tests mock their own enabled/disabled states.

The same flag can later be set on `deployment/sg-wedding-api` in the `sg-wedding`
namespace using an explicitly selected Kubernetes context. No frontend rebuild
is needed to change visibility; guests pick up the flag on a new page load.

## Verification

Backend tests use a local MCP server to check session headers, JSON/SSE parsing,
purchase-state mapping (including funded group gifts), link validation, cache
sharing/expiry, stale data, failures, and the disabled endpoint. Playwright uses
provider-shaped card fixtures for desktop/mobile search, filters, purchase links,
refresh/polling, empty states, and outages. No tests add, buy, or modify real gifts.
