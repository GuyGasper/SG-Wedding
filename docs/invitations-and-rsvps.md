# Invitation groups and RSVPs

Flyway migration `V2__invitation_groups_and_rsvps.sql` adds these tables to the
existing `wedding` schema in the `sg_wedding` database. The existing `sg_wedding`
application role owns the objects. V3 separates attendance for the two events and
adds optimistic revision checks. V4 adds private invitation-code hashes and
Spotify song selections. The API is available independently of the UI flag.

```mermaid
erDiagram
    invitee_groups ||--o{ invitees : contains
    invitee_groups ||--o| rsvps : submits
    rsvps ||--|{ rsvp_responses : records
    invitees ||--o| rsvp_responses : answers
    rsvps ||--o{ rsvp_song_requests : requests
```

| Table | Fields and purpose |
| --- | --- |
| `invitee_groups` | Generated UUID `id`, family/group `label`, positive `invited_guest_count`, `created_at`, nullable unique `invite_code_hash` |
| `invitees` | Generated UUID `id`, parent `invitee_group_id`, `full_name`, `created_at` |
| `rsvps` | `invitee_group_id` is the primary key: one current RSVP per group. Shared `allergy_dietary_notes`, legacy free-text `song_requests`, `submitted_at`, and `revision` |
| `rsvp_responses` | `invitee_id` is the primary key: explicit `welcome_party_attending` and `ceremony_reception_attending` booleans per person. `invitee_group_id` links it to the group's RSVP |
| `rsvp_song_requests` | Up to five ordered Spotify track IDs with title and artists per party; cascades with the RSVP |

## Group and attendance rules

- `invited_guest_count` is a maximum capacity, not the number attending. It may
  exceed the named invitee count while names are still being entered. Unused
  places do not create anonymous attendees.
- Each person has a stable UUID. Two people may have the same name.
- An absent `rsvps` row means the group has not submitted an RSVP.
- A submitted RSVP requires at least one named invitee and an explicit response
  for every named invitee at both events. An unchecked event is stored as `false`;
  a missing row is not silently treated as a decline.
- An RSVP with all responses set to `false` is a valid whole-group decline.
- Allergy/dietary notes and song requests belong to the whole group. Notes are
  optional free text, up to 4,000 characters. The UI selects up to five songs
  through Spotify search. Existing free-text requests are preserved and shown.
- The composite foreign key prevents a response from linking an invitee to
  another group's RSVP. Each response also requires an existing RSVP header.
- Deleting an RSVP resets that group to unanswered and removes its attendance
  responses while retaining the invitees. Deleting a group removes all its
  invitees and RSVP data.

## Transactions

Save the RSVP header and all individual decisions in one transaction. Capacity
and completeness checks are deferred until commit so a multi-person submission
is atomic. A failed check rolls back the shared notes and all individual writes.
Capacity reductions and later membership edits must also leave a consistent
group at commit. Adding a person to a submitted group requires their attendance
decision in the same transaction, or resetting the RSVP to unanswered first.

Checks serialize through a non-key parent-row update so concurrent changes
cannot exceed capacity. As with other PostgreSQL writes, a caller using snapshot
isolation must retry the entire transaction on serialization failure (`40001`).
Capacity/completeness violations use `23514`; invalid cross-group references use
`23503`. Basic not-null, unique, and foreign-key constraints remain immediate.

### Create a group and named invitees

This example reserves two places and returns the IDs needed for a later RSVP:

```sql
WITH family AS (
    INSERT INTO wedding.invitee_groups (label, invited_guest_count)
    VALUES ('Gasper Family', 2)
    RETURNING id
)
INSERT INTO wedding.invitees (invitee_group_id, full_name)
SELECT family.id, guest.full_name
FROM family
CROSS JOIN (VALUES ('Guy Gasper'), ('Sarah Eisenman')) AS guest(full_name)
RETURNING id, invitee_group_id, full_name;
```

### Save or revise the whole group's RSVP

For this `psql` example, set `group_id`, `guy_id`, and `sarah_id` to the returned
UUIDs using `\set`. Prefer the authenticated API for guest submissions; this
example is for a trusted administrator. Administrative changes should increment
the revision so already-open guest forms cannot overwrite them.

```sql
BEGIN;

SELECT id FROM wedding.invitee_groups WHERE id = :'group_id' FOR UPDATE;

INSERT INTO wedding.rsvps
    (invitee_group_id, allergy_dietary_notes, song_requests)
VALUES
    (:'group_id', 'Guy: peanut allergy. Sarah: vegetarian.', 'Dancing Queen')
ON CONFLICT (invitee_group_id) DO UPDATE SET
    allergy_dietary_notes = EXCLUDED.allergy_dietary_notes,
    song_requests = EXCLUDED.song_requests,
    submitted_at = EXCLUDED.submitted_at,
    revision = wedding.rsvps.revision + 1;

INSERT INTO wedding.rsvp_responses (invitee_id, invitee_group_id, welcome_party_attending, ceremony_reception_attending)
VALUES
    (:'guy_id', :'group_id', true, true),
    (:'sarah_id', :'group_id', false, true)
ON CONFLICT (invitee_id) DO UPDATE SET
    invitee_group_id = EXCLUDED.invitee_group_id,
    welcome_party_attending = EXCLUDED.welcome_party_attending,
    ceremony_reception_attending = EXCLUDED.ceremony_reception_attending;

COMMIT;
```

## Load the invitation CSV

Use `scripts/load-invitees.py` with Python 3. No Python database packages are
required. See [the sample CSV](examples/guest-list-template.csv).

The loader accepts the supplied spreadsheet headers or the template headers:

| CSV column | Destination |
| --- | --- |
| `Names` or `Group Label` | `invitee_groups.label` |
| `Guest Count` or `Group Count` | `invitee_groups.invited_guest_count` |
| `Member 1` through `Member 6` | One `invitees` row per nonblank cell |
| Optional `Group ID` | Existing group UUID, for retaining identity when changing a label |

`Guest Count (increasing)` is a running total and is ignored. Header case,
spaces, underscores, and hyphens are normalized. Member columns 5 and 6 are
optional, as are unused member columns/cells. Member names are loaded as written
in the CSV; the loader does not infer surnames from the group label. Groups must
have at least one named member and cannot have more named members than capacity.
The full CSV is validated before any database connection or output is made.

From the repository root in WSL, validate the supplied file without connecting
to a database:

```sh
python3 scripts/load-invitees.py \
  "/mnt/c/Users/snowl/Downloads/Sarah & Guy's Guest Load - Guest list.csv" \
  --dry-run
```

The current file validates as **77 groups, 134 named invitees, 134 invited places**.
Generate SQL to run through Bastion:

```sh
mkdir -p .local
python3 scripts/load-invitees.py \
  "/mnt/c/Users/snowl/Downloads/Sarah & Guy's Guest Load - Guest list.csv" \
  --output-sql .local/guest-list-load.sql
```

This creates a private SQL file in the ignored `.local/` directory; it does not
connect to production. The file contains guest information encoded for safe SQL
transport; encoding does not encrypt it. Keep real CSVs and generated loads out
of Git.

After deploying V2, with the existing Bastion VM SSH tunnel open, stream that
file from WSL to PostgreSQL. This example uses the infrastructure guide's local
SSH port `2222`; substitute your tunnel's port if it differs:

```sh
ssh -p 2222 -i ~/.ssh/id_ed25519 ubuntu@127.0.0.1 \
  'sudo -u postgres psql -X --set=ON_ERROR_STOP=1 --dbname=sg_wedding --file=- --quiet' \
  < .local/guest-list-load.sql
```

Alternatively, upload the generated SQL through your verified SSH session and
run `sudo -u postgres psql -X --set=ON_ERROR_STOP=1 --dbname=sg_wedding --file=guest-list-load.sql`
in the VM shell. The SQL switches to the restricted `sg_wedding` role inside its
transaction. It prints created/updated/unchanged counts for groups and invitees.
`ON_ERROR_STOP` is required so any failed statement prevents a commit.

If you instead have the Bastion **database** tunnel and a local `psql` client,
the script can execute directly using libpq's `PG*` connection environment:

```sh
export PGHOST=127.0.0.1 PGPORT=15432 PGUSER=sg_wedding
export PGSSLMODE=verify-full PGSSLROOTCERT=/path/to/root.crt
python3 scripts/load-invitees.py /path/to/guest-list.csv --apply
```

Use the app database password when prompted or your existing protected PostgreSQL
password file. The script fixes the destination database to `sg_wedding`, checks
that V2 exists, and does not log passwords.

### Repeat imports and RSVP preservation

- Group IDs are deterministic from normalized labels unless `Group ID` is given.
  For a label rename, supply the existing UUID in `Group ID`; otherwise a changed
  label identifies a new group. You can export IDs with
  `SELECT id, label FROM wedding.invitee_groups ORDER BY label;`.
- Member IDs are deterministic from the parent ID and normalized member name,
  with separate IDs for identical names. Moving a name between member columns
  does not change that person's ID.
- Existing counts and display capitalization can be updated. Adding named
  members is allowed while a group has not submitted an RSVP.
- The importer never deletes groups/invitees, overwrites RSVP notes, or changes
  attendance decisions. Groups omitted from a later file are retained.
- A file that omits or renames an existing member is rejected for review, rather
  than removing that person or accidentally replacing their RSVP identity.
  Adding members to a group that already submitted an RSVP is also rejected.
- A conflicting existing group label with a different ID is rejected instead of
  being silently duplicated. Use its explicit `Group ID` for an existing empty
  group; existing manually-created invitees with different IDs need a separate
  reviewed reconciliation.
- All rows load in one transaction. A failure rolls back the whole load.

## Migration and verification

Deploying an API image containing V2 runs the migration automatically through
Flyway on startup. Keep V1 unchanged; do not run unversioned production DDL or
baseline the existing schema. This change adds the schema and tests without
seeding real guest records or applying changes to production during development.

From the repository root, with Docker running:

```sh
mvn -B -ntp -f backend/pom.xml verify
```

`InvitationSchemaTest` exercises real PostgreSQL 16 with the restricted app role,
including a V1-to-V2 upgrade, shared group fields, individual attendance,
resubmissions, declines, duplicate names, capacity, membership isolation, atomic
rollback, cascade behavior, and concurrent edits at all supported transaction
isolation levels. It also executes the actual generated guest-load SQL to verify
repeat imports, optional members 5/6, stable IDs, RSVP preservation, and atomic
rejection of conflicting guest data. Parser and CLI coverage runs in the normal
Python suite:

```sh
python3 -m unittest discover -s scripts/tests -v
```
