package com.sg2027wedding;

import java.sql.Connection;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import static com.sg2027wedding.RsvpModels.*;

@Service
class RsvpService {
    private final JdbcTemplate jdbc;
    private final SpotifyService spotify;
    private final TransactionTemplate reads;
    private final TransactionTemplate writes;

    RsvpService(JdbcTemplate jdbc, SpotifyService spotify) {
        this.jdbc = jdbc;
        this.spotify = spotify;
        var manager = new DataSourceTransactionManager(Objects.requireNonNull(jdbc.getDataSource()));
        writes = new TransactionTemplate(manager);
        reads = new TransactionTemplate(manager);
        reads.setReadOnly(true);
        reads.setIsolationLevel(Connection.TRANSACTION_REPEATABLE_READ);
    }

    UUID authenticate(String code) {
        List<UUID> ids = jdbc.queryForList("SELECT id FROM wedding.invitee_groups WHERE invite_code_hash = ?", UUID.class, InvitationCodes.hash(code));
        if (ids.isEmpty()) throw InvitationCodes.invalid();
        return ids.getFirst();
    }

    Party lookup(String code) {
        return reads.execute(status -> party(authenticate(code)));
    }

    Party save(String code, SaveRequest request) {
        if (request == null || request.revision() == null || request.revision() < 0
                || request.members() == null || request.members().isEmpty() || request.members().size() > 100) {
            throw bad("Please provide a complete response for your party.");
        }
        String notes = text(request.allergyDietaryNotes(), 4000, "Dietary notes");
        List<Song> songs = request.requestedSongs() == null ? List.of() : request.requestedSongs();
        if (songs.size() > 5) throw bad("Please choose at most five song requests.");
        var songIds = new HashSet<String>();
        for (Song song : songs) {
            if (song == null || song.id() == null || !song.id().matches("[A-Za-z0-9]{22}") || !songIds.add(song.id())) {
                throw bad("Please choose distinct songs from the Spotify search results.");
            }
            if (text(song.title(), 300, "Song title").isBlank() || text(song.artists(), 500, "Song artists").isBlank()) {
                throw bad("Each song needs a title and artist.");
            }
        }
        var ids = new HashSet<UUID>();
        for (Decision member : request.members()) {
            if (member == null || member.inviteeId() == null || member.welcomePartyAttending() == null
                    || member.ceremonyReceptionAttending() == null || !ids.add(member.inviteeId())) {
                throw bad("Please provide both attendance choices for every person in your party.");
            }
        }
        return writes.execute(status -> {
            UUID group = authenticate(code);
            // Membership edits and other family submissions serialize on this row.
            jdbc.queryForObject("SELECT id FROM wedding.invitee_groups WHERE id = ? FOR UPDATE", UUID.class, group);
            // A code may have been rotated while this request waited for the lock.
            if (!group.equals(authenticate(code))) throw InvitationCodes.invalid();
            var expected = new HashSet<>(jdbc.queryForList("SELECT id FROM wedding.invitees WHERE invitee_group_id = ?", UUID.class, group));
            if (!ids.equals(expected)) throw bad("Please include every person in your party, with no extra guests.");
            List<Long> revisions = jdbc.queryForList("SELECT revision FROM wedding.rsvps WHERE invitee_group_id = ?", Long.class, group);
            long current = revisions.isEmpty() ? 0 : revisions.getFirst();
            if (request.revision() != current) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Your party's RSVP has changed. Reopen the form to see the latest response.");
            }
            jdbc.update("""
                INSERT INTO wedding.rsvps (invitee_group_id, allergy_dietary_notes)
                VALUES (?, ?) ON CONFLICT (invitee_group_id) DO UPDATE SET
                    allergy_dietary_notes = EXCLUDED.allergy_dietary_notes,
                    submitted_at = CURRENT_TIMESTAMP, revision = wedding.rsvps.revision + 1
                """, group, notes);
            for (Decision member : request.members()) {
                jdbc.update("""
                    INSERT INTO wedding.rsvp_responses
                        (invitee_id, invitee_group_id, welcome_party_attending, ceremony_reception_attending)
                    VALUES (?, ?, ?, ?) ON CONFLICT (invitee_id) DO UPDATE SET
                        invitee_group_id = EXCLUDED.invitee_group_id,
                        welcome_party_attending = EXCLUDED.welcome_party_attending,
                        ceremony_reception_attending = EXCLUDED.ceremony_reception_attending
                    """, member.inviteeId(), group, member.welcomePartyAttending(), member.ceremonyReceptionAttending());
            }
            jdbc.update("DELETE FROM wedding.rsvp_song_requests WHERE invitee_group_id = ?", group);
            for (int position = 0; position < songs.size(); position++) {
                Song song = songs.get(position);
                jdbc.update("INSERT INTO wedding.rsvp_song_requests (invitee_group_id, spotify_track_id, title, artists, position) VALUES (?, ?, ?, ?, ?)",
                        group, song.id(), song.title().strip(), song.artists().strip(), position);
            }
            return party(group);
        });
    }

    private Party party(UUID id) {
        var group = jdbc.queryForMap("SELECT label, invited_guest_count FROM wedding.invitee_groups WHERE id = ?", id);
        var members = jdbc.query("""
            SELECT i.id, i.full_name, coalesce(r.welcome_party_attending, false) AS welcome,
                   coalesce(r.ceremony_reception_attending, false) AS ceremony
            FROM wedding.invitees i LEFT JOIN wedding.rsvp_responses r ON r.invitee_id = i.id
            WHERE i.invitee_group_id = ? ORDER BY i.full_name, i.id
            """, (row, n) -> new Member(row.getObject("id", UUID.class), row.getString("full_name"), row.getBoolean("welcome"), row.getBoolean("ceremony")), id);
        var rsvp = jdbc.queryForList("SELECT revision, allergy_dietary_notes, song_requests FROM wedding.rsvps WHERE invitee_group_id = ?", id);
        var songs = jdbc.query("SELECT spotify_track_id, title, artists FROM wedding.rsvp_song_requests WHERE invitee_group_id = ? ORDER BY position",
                (row, n) -> Song.track(row.getString(1), row.getString(2), row.getString(3)), id);
        return new Party(id, (String) group.get("label"), (Integer) group.get("invited_guest_count"), members,
                !rsvp.isEmpty(), rsvp.isEmpty() ? 0 : ((Number) rsvp.getFirst().get("revision")).longValue(),
                rsvp.isEmpty() ? "" : (String) rsvp.getFirst().get("allergy_dietary_notes"),
                rsvp.isEmpty() ? "" : (String) rsvp.getFirst().get("song_requests"), songs, spotify.available());
    }

    static String text(String value, int maximum, String label) {
        if (value == null) return "";
        if (value.length() > maximum || value.indexOf('\0') >= 0) throw bad(label + " is too long or contains unsupported characters.");
        return value.strip();
    }

    static ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
