ALTER TABLE wedding.invitee_groups ADD COLUMN invite_code_hash text
    CHECK (invite_code_hash IS NULL OR invite_code_hash ~ '^[0-9a-f]{64}$');
CREATE UNIQUE INDEX invitee_groups_code_hash_idx ON wedding.invitee_groups (invite_code_hash)
    WHERE invite_code_hash IS NOT NULL;

CREATE TABLE wedding.rsvp_song_requests (
    invitee_group_id uuid NOT NULL REFERENCES wedding.rsvps (invitee_group_id) ON DELETE CASCADE,
    spotify_track_id text NOT NULL CHECK (spotify_track_id ~ '^[A-Za-z0-9]{22}$'),
    title text NOT NULL CHECK (length(title) BETWEEN 1 AND 300),
    artists text NOT NULL CHECK (length(artists) BETWEEN 1 AND 500),
    position smallint NOT NULL CHECK (position BETWEEN 0 AND 4),
    PRIMARY KEY (invitee_group_id, spotify_track_id),
    UNIQUE (invitee_group_id, position)
);

COMMENT ON COLUMN wedding.invitee_groups.invite_code_hash IS
    'SHA-256 of the normalized private invitation code; plaintext codes stay outside the database';
COMMENT ON TABLE wedding.rsvp_song_requests IS
    'Up to five Spotify track requests shared by the invitation group; no Spotify access tokens are stored';
