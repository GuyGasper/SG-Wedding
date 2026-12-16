# Registry page and feature flag

The `/registry` page links to Sarah and Guy's hosted registry on The Knot. The
Knot handles browsing, checkout, purchase tracking, shipping, and gift management.
Our site does not fetch gifts, embed checkout, or maintain purchase status. The
previous MyRegistry MCP service and `/api/registry/gifts` endpoint have been removed.

## Set up The Knot

1. Sign up or log in at https://www.theknot.com/registry and choose Create a registry.
2. Use Sarah Eisenman and Guy Gasper, October 2, 2027, Burlington, Wisconsin.
3. Configure the recipient shipping address directly in The Knot account. This
   address is not stored in our site or its source code.
4. Add the desired gifts. Gifts from The Knot's own catalog can be purchased on
   The Knot; linked retailer gifts can send guests to the retailer.
5. Copy the **public guest registry link** from Registry Settings / Registry URL.
   Open it signed out and check the names, gifts, address selection, and mobile flow.
6. Set `THE_KNOT_REGISTRY_URL` on the wedding API. This is public configuration,
   not an API credential. Do not use an account-management or signup URL.

The configured public guest registry is:

https://registry.theknot.com/guy-gasper-sarah-eisenman-october-2027-wi/83070746

Verified signed out: Guy Gasper and Sarah Eisenman, Burlington, WI, October 2,
2027. Gifts have not been added yet. `THE_KNOT_REGISTRY_URL` can override this
default without rebuilding. If explicitly blank or invalid, an enabled page
shows a coming-soon message and no external button.

## Visibility and configuration

`REGISTRY_UI_ENABLED` defaults to `false`, independently of `RSVP_UI_ENABLED`.
`/api/features` returns `registryUiEnabled` and, only when enabled, `registryUrl`.
The API accepts HTTPS links on `www.theknot.com`, `theknot.com`, or
`registry.theknot.com`; empty, malformed, or other-host links remain unconfigured.

The existing runtime flag controls the Registry navigation entry, page, and FAQ
link. Disabled, missing, non-boolean, or failed feature configuration redirects
direct `/registry` visits home. No provider content is loaded before a guest
clicks the registry button. The button opens The Knot in a new tab.

Keep `REGISTRY_UI_ENABLED=false` in production until the registry is ready. The
flag hides the link on **our site**; manage the hosted registry's visibility
separately in The Knot. GitHub release promotion explicitly sets both guest UI
flags to `false` and checks `/api/features` over HTTPS on both domains. Existing
Kubernetes overrides cannot enable the tabs during deployment, and image
rollback also keeps the flags off. Local preview settings are not deployed.

## Local preview

From the repo root in WSL (the public guest URL is already configured):

```sh
REGISTRY_UI_ENABLED=true docker compose \
  -f compose.yaml -f compose.ci.yaml -f compose.local.yaml up --build -d
```

Open http://127.0.0.1:8088/registry. Set `THE_KNOT_REGISTRY_URL` in the environment
before starting Compose if you need a different guest URL. Include
`RSVP_UI_ENABLED=true` only if you also
want to preview RSVP. Leave both flags false for the full CI browser suite;
feature-specific tests mock their enabled and disabled states.

For production, the default guest URL is included in the API configuration.
An optional `THE_KNOT_REGISTRY_URL` override can be set on
`deployment/sg-wedding-api` in the `sg-wedding` namespace using an explicitly
selected Kubernetes context. Keep `REGISTRY_UI_ENABLED=false` until launch.
The pre-invitation policy in `scripts/deploy-release.py` and its
`--expect-guest-ui-disabled` smoke check must be updated deliberately at launch;
otherwise each subsequent release will set both flags back to false.
Changing these runtime values does not require a frontend rebuild; browsers read
them on a new page load.

## Verification

Backend tests check URL validation, hidden-link behavior, runtime configuration,
and that the retired gifts endpoint is unavailable even when Registry is enabled.
Desktop/mobile browser tests check the external link, coming-soon state, navigation,
FAQ, overflow, and that the page makes no gift-provider or polling requests.
