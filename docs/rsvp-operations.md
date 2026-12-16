# RSVP setup and release

The API and migrations can deploy while the guest-facing RSVP tab remains hidden.
`RSVP_UI_ENABLED` defaults to `false`. The frontend fetches `/api/features` at page
load and fails closed if the request fails. Direct `/rsvp` visits redirect home
while disabled. This flag controls presentation; invitation-code authentication
protects every party lookup, save, and Spotify search even while the UI is hidden.

## Invitation codes

Load the guest CSV using [the existing importer](invitations-and-rsvps.md#load-the-invitation-csv),
then issue a private code for each party from the same CSV:

```sh
python3 scripts/issue-invitation-codes.py /secure/path/guest-list.csv \
  --manifest .local/invitation-codes.json \
  --output-sql .local/invitation-code-hashes.sql
```

The manifest contains plaintext codes for printing invitations. Keep it private,
back it up securely, and exclude it from Git. Generated files have mode `0600`.
Each code has 12 cryptographically random characters, formatted `XXXX-XXXX-XXXX`.
The database stores only a SHA-256 hash of the uppercase code without spaces or
hyphens. Codes are party credentials: anyone with a party's code can view and
update that party's response. There is no public name search or party directory.

Rerunning with the same manifest reuses existing codes, even if rows are reordered
or omitted from a later CSV. Do not discard the manifest and regenerate codes for
already-printed invitations. Apply the SQL through the existing Bastion session:

```sh
ssh -p 2222 -i ~/.ssh/id_ed25519 ubuntu@127.0.0.1 \
  'sudo -u postgres psql -X --set=ON_ERROR_STOP=1 --dbname=sg_wedding --file=- --quiet' \
  < .local/invitation-code-hashes.sql
```

The transaction refuses missing groups and refuses to overwrite a different
existing code. It never changes members or RSVP answers. For an intentional code
rotation, revoke the group's existing hash in an administrator transaction, update
its private manifest entry, and reapply the generated SQL. Old codes stop working.
Protect the manifest as carefully as the invitation codes themselves.

## Spotify

Search uses the Spotify Client Credentials flow on the Java backend. Guests do
not log in to Spotify. The client secret and cached token never reach React.
The selected tracks link back to Spotify and display its official logo.

For local development, put `SPOTIFY_CLIENT_ID` and `SPOTIFY_CLIENT_SECRET` in
`.local/spotify.env` (ignored by Git, mode `0600`). `compose.local.yaml` optionally
loads this file for the API only. Production uses an optional Kubernetes Secret
named `rsvp-spotify-credentials` in namespace `sg-wedding`, containing these same
two keys. Provision it from a protected environment file with kubectl; do not
store Spotify credentials in GitHub build variables or frontend `VITE_*` values.
The release deployer and infrastructure API manifest reference this Secret.

Search is debounced, requires an invitation code, and returns at most eight tracks.
The backend caches its access token, retries once after an expired token, and
returns a friendly error when Spotify is unavailable or rate limited. An RSVP
can still be saved without songs. This is song selection, without playback or
creating a Spotify playlist. Spotify Development Mode quotas still apply.

## Local preview and launch flag

```sh
RSVP_UI_ENABLED=true docker compose -f compose.yaml -f compose.ci.yaml \
  -f compose.local.yaml up --build -d
# http://127.0.0.1:8088/rsvp
```

Run the ordinary CI browser suite with the local flag disabled; individual RSVP
browser tests explicitly mock the feature response to test both states. For Vite
against the Compose API use `API_PROXY_TARGET=http://127.0.0.1:8089 npm run dev`.

When invitations go out, enable the API runtime flag with the explicitly selected
production context (no frontend image rebuild):

First update the pre-invitation release policy in `scripts/deploy-release.py`
and its `--expect-guest-ui-disabled` HTTPS smoke check. Until that policy changes,
every GitHub deployment explicitly sets both RSVP and Registry off, even if a
previous Kubernetes override enabled them. Local Compose settings are separate.

```sh
kubectl --context "$KUBE_CONTEXT" -n sg-wedding set env deployment/sg-wedding-api RSVP_UI_ENABLED=true
kubectl --context "$KUBE_CONTEXT" -n sg-wedding rollout status deployment/sg-wedding-api
```

New page loads then show the RSVP tab. Set it to `false` to hide the tab again;
existing RSVP records remain intact. Keep it **false in production until launch**.

## API contract

- `GET /api/features`: public runtime UI flags; no secret configuration.
- `POST /api/rsvp/lookup`: JSON `{ "inviteCode": "XXXX-XXXX-XXXX" }` returns the
  authenticated party, members, current attendance and notes, selected songs,
  revision, and song-search availability.
- `PUT /api/rsvp`: `Authorization: Bearer <invitation code>` and JSON with
  `revision`, `members: [{inviteeId, welcomePartyAttending, ceremonyReceptionAttending}]`,
  `allergyDietaryNotes`, and `requestedSongs: [{id,title,artists}]`.
- `GET /api/rsvp/songs?query=...`: same authorization header; returns Spotify
  track metadata and canonical links. The invitation code is never in the URL.

Responses use `Cache-Control: no-store`. Submissions require the exact membership
set with both booleans explicitly provided. One transaction saves the entire
party. Stale or concurrent submissions return `409`; reopening fetches the latest
response. `401` means an invalid/revoked code, `400` a malformed response, and
`429`/`503` a temporary Spotify problem. RSVP writes do not depend on Spotify.

V3 preserves existing `attending` values as ceremony/reception attendance and
backfills welcome-party attendance to false; it does not infer acceptance of a
separate event. V4 leaves existing parties without a code until codes are issued.
The older status-only API remains compatible with these additive feature tables
if an image rollback is needed; migrations are never reversed automatically.
