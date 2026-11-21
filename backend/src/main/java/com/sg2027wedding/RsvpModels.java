package com.sg2027wedding;

import java.util.List;
import java.util.UUID;

final class RsvpModels {
    record LookupRequest(String inviteCode) {}
    record Member(UUID id, String name, boolean welcomePartyAttending, boolean ceremonyReceptionAttending) {}
    record Song(String id, String title, String artists, String spotifyUrl) {
        static Song track(String id, String title, String artists) {
            return new Song(id, title, artists, "https://open.spotify.com/track/" + id);
        }
    }
    record Party(UUID id, String label, int invitedGuestCount, List<Member> members,
                 boolean submitted, long revision, String allergyDietaryNotes, String songRequests,
                 List<Song> requestedSongs, boolean spotifySearchAvailable) {}
    record Decision(UUID inviteeId, Boolean welcomePartyAttending, Boolean ceremonyReceptionAttending) {}
    record SaveRequest(Long revision, List<Decision> members, String allergyDietaryNotes, List<Song> requestedSongs) {}
    record ApiError(String message) {}
}
