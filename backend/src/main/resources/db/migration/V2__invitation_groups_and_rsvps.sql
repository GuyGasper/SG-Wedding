CREATE TABLE wedding.invitee_groups (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    label text NOT NULL CHECK (label ~ '[^[:space:]]'),
    invited_guest_count integer NOT NULL CHECK (invited_guest_count > 0),
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE wedding.invitees (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    invitee_group_id uuid NOT NULL REFERENCES wedding.invitee_groups (id) ON DELETE CASCADE,
    full_name text NOT NULL CHECK (full_name ~ '[^[:space:]]'),
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (id, invitee_group_id)
);
CREATE INDEX invitees_group_idx ON wedding.invitees (invitee_group_id);

-- The group ID is also the RSVP's primary key: one current RSVP per invitation.
CREATE TABLE wedding.rsvps (
    invitee_group_id uuid PRIMARY KEY REFERENCES wedding.invitee_groups (id) ON DELETE CASCADE,
    allergy_dietary_notes text NOT NULL DEFAULT '',
    song_requests text NOT NULL DEFAULT '',
    submitted_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE wedding.rsvp_responses (
    invitee_id uuid PRIMARY KEY,
    invitee_group_id uuid NOT NULL REFERENCES wedding.rsvps (invitee_group_id) ON DELETE CASCADE,
    attending boolean NOT NULL,
    FOREIGN KEY (invitee_id, invitee_group_id)
        REFERENCES wedding.invitees (id, invitee_group_id) ON DELETE CASCADE
);
CREATE INDEX rsvp_responses_group_idx ON wedding.rsvp_responses (invitee_group_id);

COMMENT ON COLUMN wedding.invitee_groups.invited_guest_count IS
    'Maximum invitation capacity, including any places whose invitee names are not yet known';
COMMENT ON TABLE wedding.rsvps IS
    'One submitted response per group; dietary notes and song requests apply to the whole group';
COMMENT ON TABLE wedding.rsvp_responses IS
    'One explicit attendance decision per named invitee, belonging to the same group as the RSVP';
COMMENT ON COLUMN wedding.rsvps.song_requests IS
    'Free-text requests for now; no Spotify account or API integration is required';

-- Validate the final transaction state, so a whole family's RSVP can be saved
-- atomically. There is no RSVP row while a group has not submitted a response;
-- unchecked invitees are saved explicitly with attending = false.
CREATE FUNCTION wedding.validate_invitee_group() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE
    affected_groups uuid[];
    checked_group uuid;
    capacity integer;
    invitee_count bigint;
    response_count bigint;
BEGIN
    -- Validation serializes through a no-op capacity update below. That update
    -- creates a row version for snapshot-isolated transactions, but does not
    -- itself change an invariant or require another validation pass.
    IF TG_TABLE_NAME = 'invitee_groups' AND TG_OP = 'UPDATE' THEN
        IF OLD.id = NEW.id AND OLD.invited_guest_count = NEW.invited_guest_count THEN
            RETURN NULL;
        END IF;
    END IF;

    IF TG_TABLE_NAME = 'invitee_groups' THEN
        IF TG_OP = 'DELETE' THEN
            affected_groups := ARRAY[OLD.id];
        ELSIF TG_OP = 'UPDATE' THEN
            affected_groups := ARRAY[OLD.id, NEW.id];
        ELSE
            affected_groups := ARRAY[NEW.id];
        END IF;
    ELSIF TG_OP = 'DELETE' THEN
        affected_groups := ARRAY[OLD.invitee_group_id];
    ELSIF TG_OP = 'UPDATE' THEN
        affected_groups := ARRAY[OLD.invitee_group_id, NEW.invitee_group_id];
    ELSE
        affected_groups := ARRAY[NEW.invitee_group_id];
    END IF;

    FOR checked_group IN SELECT DISTINCT unnest(affected_groups) ORDER BY 1 LOOP
        -- Serialize writers for the same family. Updating a non-key column
        -- permits FK KEY SHARE locks and causes stale snapshot writers to
        -- retry with SQLSTATE 40001 rather than validating an outdated count.
        UPDATE wedding.invitee_groups SET invited_guest_count = invited_guest_count
            WHERE id = checked_group RETURNING invited_guest_count INTO capacity;
        IF NOT FOUND THEN
            CONTINUE; -- The group and its children were deleted together.
        END IF;

        SELECT count(*) INTO invitee_count FROM wedding.invitees
            WHERE invitee_group_id = checked_group;
        IF invitee_count > capacity THEN
            RAISE EXCEPTION 'Named invitees exceed the invitation capacity'
                USING ERRCODE = '23514', CONSTRAINT = 'invitee_groups_capacity';
        END IF;

        IF EXISTS (SELECT 1 FROM wedding.rsvps WHERE invitee_group_id = checked_group) THEN
            SELECT count(*) INTO response_count FROM wedding.rsvp_responses
                WHERE invitee_group_id = checked_group;
            IF invitee_count = 0 OR response_count <> invitee_count THEN
                RAISE EXCEPTION 'An RSVP must include an attendance decision for every named invitee'
                    USING ERRCODE = '23514', CONSTRAINT = 'rsvps_complete_group';
            END IF;
        END IF;
    END LOOP;
    RETURN NULL;
END;
$$;

CREATE CONSTRAINT TRIGGER invitee_groups_consistency
    AFTER INSERT OR UPDATE OR DELETE ON wedding.invitee_groups
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW
    EXECUTE FUNCTION wedding.validate_invitee_group();

CREATE CONSTRAINT TRIGGER invitees_consistency
    AFTER INSERT OR UPDATE OR DELETE ON wedding.invitees
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW
    EXECUTE FUNCTION wedding.validate_invitee_group();

CREATE CONSTRAINT TRIGGER rsvps_consistency
    AFTER INSERT OR UPDATE OR DELETE ON wedding.rsvps
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW
    EXECUTE FUNCTION wedding.validate_invitee_group();

CREATE CONSTRAINT TRIGGER rsvp_responses_consistency
    AFTER INSERT OR UPDATE OR DELETE ON wedding.rsvp_responses
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW
    EXECUTE FUNCTION wedding.validate_invitee_group();
