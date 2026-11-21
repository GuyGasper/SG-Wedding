-- Existing attendance referred to the wedding ceremony/reception. Do not infer
-- that someone also accepted the separate welcome-party invitation.
ALTER TABLE wedding.rsvp_responses
    RENAME COLUMN attending TO ceremony_reception_attending;
ALTER TABLE wedding.rsvp_responses
    ADD COLUMN welcome_party_attending boolean NOT NULL DEFAULT false;
ALTER TABLE wedding.rsvp_responses
    ALTER COLUMN welcome_party_attending DROP DEFAULT;

ALTER TABLE wedding.rsvps
    ADD COLUMN revision bigint NOT NULL DEFAULT 1 CHECK (revision > 0);

COMMENT ON COLUMN wedding.rsvp_responses.welcome_party_attending IS
    'Individual Friday welcome-party decision, independent of ceremony/reception attendance';
COMMENT ON COLUMN wedding.rsvp_responses.ceremony_reception_attending IS
    'Individual Saturday ceremony and reception decision';
COMMENT ON COLUMN wedding.rsvps.revision IS
    'Increment on each RSVP save; reject stale revisions to prevent lost family updates';
