import { FormEvent, useEffect, useRef, useState } from 'react';

type Member = { id: string; name: string; welcomePartyAttending: boolean; ceremonyReceptionAttending: boolean };
type Song = { id: string; title: string; artists: string; spotifyUrl: string };
type Party = {
  id: string; label: string; invitedGuestCount: number; members: Member[];
  submitted: boolean; revision: number; allergyDietaryNotes: string; songRequests: string;
  requestedSongs: Song[]; spotifySearchAvailable: boolean;
};

async function readResponse<T>(response: Response): Promise<T> {
  const body = await response.json().catch(() => null);
  if (!response.ok) throw new Error(body?.message || 'We could not complete that request. Please try again.');
  return body as T;
}

export function Rsvp() {
  const [code, setCode] = useState('');
  const [party, setParty] = useState<Party | null>(null);
  const [checking, setChecking] = useState(false);
  const [lookupError, setLookupError] = useState('');
  const [message, setMessage] = useState('');
  const [open, setOpen] = useState(false);
  const lookupSequence = useRef(0);
  const openButton = useRef<HTMLButtonElement>(null);

  async function checkCode(event: FormEvent) {
    event.preventDefault();
    const sequence = ++lookupSequence.current;
    setChecking(true); setLookupError(''); setMessage(''); setParty(null);
    try {
      const result = await readResponse<Party>(await fetch('/api/rsvp/lookup', {
        method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ inviteCode: code }),
      }));
      if (sequence === lookupSequence.current) setParty(result);
    } catch (error) {
      if (sequence === lookupSequence.current) setLookupError((error as Error).message);
    } finally {
      if (sequence === lookupSequence.current) setChecking(false);
    }
  }

  async function openRsvp() {
    const sequence = ++lookupSequence.current;
    setChecking(true); setLookupError('');
    try {
      const latest = await readResponse<Party>(await fetch('/api/rsvp/lookup', {
        method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ inviteCode: code }),
      }));
      if (sequence === lookupSequence.current) { setParty(latest); setOpen(true); }
    } catch (failure) {
      if (sequence === lookupSequence.current) { setLookupError((failure as Error).message); setParty(null); }
    } finally { if (sequence === lookupSequence.current) setChecking(false); }
  }

  return (
    <main id="content" className="rsvp-page">
      <p className="rsvp-script">we can't wait to celebrate with you</p>
      <h1>RSVP</h1>
      <p>Enter the code from your invitation to find your party.</p>
      <form className="invitation-code-form" onSubmit={checkCode}>
        <label htmlFor="invitation-code">Invitation code</label>
        <div className="invitation-code-row">
          <input id="invitation-code" value={code} maxLength={32} autoComplete="off" spellCheck={false}
            autoCapitalize="characters" placeholder="XXXX-XXXX-XXXX" required
            aria-describedby={lookupError ? 'invitation-code-error' : undefined}
            aria-invalid={Boolean(lookupError)}
            onChange={event => {
              lookupSequence.current++; setCode(event.target.value); setParty(null); setLookupError(''); setChecking(false); setMessage('');
            }} />
          <button className="rsvp-button" disabled={checking || !code.trim()}>{checking ? 'Checking…' : 'Find my party'}</button>
        </div>
      </form>
      {lookupError && <p id="invitation-code-error" className="rsvp-error" role="alert">{lookupError}</p>}
      {party && <div className="rsvp-party-row">
        <p className="rsvp-party-found" role="status">{party.label}</p>
        <button ref={openButton} className="rsvp-button rsvp-open" disabled={checking} onClick={openRsvp}>
          {party.submitted ? 'Update RSVP' : 'RSVP'}
        </button>
      </div>}
      {message && <p className="rsvp-confirmation" role="status">{message}</p>}
      {open && party && <RsvpModal code={code} party={party} onClose={() => { setOpen(false); openButton.current?.focus(); }}
        onSaved={saved => { setParty(saved); setMessage('Thank you! Your party’s RSVP has been saved.'); }} />}
    </main>
  );
}

function RsvpModal({ code, party, onClose, onSaved }: { code: string; party: Party; onClose: () => void; onSaved: (party: Party) => void }) {
  const dialog = useRef<HTMLDialogElement>(null);
  const [members, setMembers] = useState(party.members);
  const [notes, setNotes] = useState(party.allergyDietaryNotes);
  const [songs, setSongs] = useState(party.requestedSongs);
  const [query, setQuery] = useState('');
  const [results, setResults] = useState<Song[]>([]);
  const [searching, setSearching] = useState(false);
  const [searchMessage, setSearchMessage] = useState('');
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState('');

  useEffect(() => {
    const element = dialog.current;
    element?.showModal();
    const previous = document.body.style.overflow;
    document.body.style.overflow = 'hidden';
    return () => { element?.close(); document.body.style.overflow = previous; };
  }, []);

  function close() {
    dialog.current?.close();
    onClose();
  }

  useEffect(() => {
    const controller = new AbortController();
    setResults([]); setSearchMessage(''); setSearching(false);
    if (query.trim().length < 2 || !party.spotifySearchAvailable) return () => controller.abort();
    const timer = window.setTimeout(async () => {
      setSearching(true);
      try {
        const found = await readResponse<Song[]>(await fetch('/api/rsvp/songs?query=' + encodeURIComponent(query.trim()), {
          headers: { Authorization: 'Bearer ' + code }, signal: controller.signal,
        }));
        if (!controller.signal.aborted) { setResults(found); setSearchMessage(found.length ? '' : 'No songs found. Try another title or artist.'); }
      } catch (failure) {
        if (!controller.signal.aborted) setSearchMessage((failure as Error).message);
      } finally { if (!controller.signal.aborted) setSearching(false); }
    }, 350);
    return () => { clearTimeout(timer); controller.abort(); };
  }, [query, code, party.spotifySearchAvailable]);

  async function save(event: FormEvent) {
    event.preventDefault(); setSaving(true); setError('');
    try {
      const saved = await readResponse<Party>(await fetch('/api/rsvp', {
        method: 'PUT', headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + code },
        body: JSON.stringify({ revision: party.revision, members: members.map(({ id, ...attendance }) => ({
          inviteeId: id, welcomePartyAttending: attendance.welcomePartyAttending, ceremonyReceptionAttending: attendance.ceremonyReceptionAttending,
        })), allergyDietaryNotes: notes, requestedSongs: songs }),
      }));
      onSaved(saved); close();
    } catch (failure) { setError((failure as Error).message); setSaving(false); }
  }

  return (
    <dialog ref={dialog} className="rsvp-modal" aria-labelledby="rsvp-party-title"
      onCancel={event => { event.preventDefault(); if (!saving) close(); }}>
      <form onSubmit={save}>
        <header className="rsvp-modal-header">
          <h2 id="rsvp-party-title">{party.label}</h2>
        </header>
        {([
          ['welcomePartyAttending', <>Who will be attending the <em>Welcome Party</em> from your group?</>],
          ['ceremonyReceptionAttending', <>Who will be attending the <em>Ceremony &amp; Reception</em> from your group?</>],
        ] as const).map(([field, label]) => (
          <fieldset key={field} disabled={saving}>
            <legend>{label}</legend>
            <div className="rsvp-guests">{members.map(member => (
              <label className="rsvp-guest" key={member.id}>
                <input type="checkbox" checked={member[field]} onChange={event => {
                  const checked = event.target.checked;
                  setMembers(current => current.map(person => person.id === member.id ? { ...person, [field]: checked } : person));
                }} />
                <span>{member.name}</span>
              </label>
            ))}</div>
          </fieldset>
        ))}
        <div className="rsvp-form-section">
          <label htmlFor="dietary-notes">Do you have any food allergies or dietary restrictions?</label>
          <textarea id="dietary-notes" rows={3} maxLength={4000} value={notes} disabled={saving}
            onChange={event => setNotes(event.target.value)} />
        </div>
        <div className="rsvp-form-section">
          <label htmlFor="song-search">Do you have any song requests for the reception?</label>
          <div className="rsvp-spotify-picker">
            <div className="rsvp-spotify-header">
              <a className="rsvp-spotify-credit" href="https://open.spotify.com/" target="_blank" rel="noreferrer" aria-label="Open Spotify">
                <img src="/images/spotify-logo-white.svg" alt="Spotify" width="100" height="30" />
              </a>
              <span className="rsvp-song-count">{songs.length}/5 selected</span>
            </div>
            {party.spotifySearchAvailable ? <div className="rsvp-spotify-search">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" aria-hidden="true">
                <circle cx="10.5" cy="10.5" r="6.5" /><path d="m16 16 5 5" />
              </svg>
              <input id="song-search" type="search" value={query} maxLength={100} autoComplete="off" enterKeyHint="search"
                placeholder="Search songs or artists" disabled={saving} onChange={event => setQuery(event.target.value)}
                onKeyDown={event => {
                  if (event.key === 'Enter' && !event.nativeEvent.isComposing) event.preventDefault();
                }} />
            </div> : <p className="rsvp-hint">Song search is temporarily unavailable. You can save your RSVP and add songs later.</p>}
            <p className="rsvp-search-status" role="status">{searching ? 'Searching Spotify…' : searchMessage}</p>
            {results.length > 0 && <div className="rsvp-search-results">
              <h3 className="rsvp-song-section-title">Search results</h3>
              <ul className="rsvp-songs rsvp-songs--results" aria-label="Spotify search results">{results.map(song => (
                <li key={song.id}>
                  <SongLink song={song} />
                  <button type="button" className="rsvp-song-button" disabled={saving || songs.length >= 5 || songs.some(item => item.id === song.id)}
                    onClick={() => setSongs(current => [...current, song])} aria-label={'Add ' + song.title}>
                    {songs.some(item => item.id === song.id) ? 'Added' : 'Add'}
                  </button>
                </li>
              ))}</ul>
            </div>}
            {songs.length > 0 && <div className="rsvp-selected-songs">
              <h3 className="rsvp-song-section-title">Your requests</h3>
              <ul className="rsvp-songs" aria-label="Selected song requests">{songs.map(song => <li key={song.id}>
                <SongLink song={song} />
                <button type="button" className="rsvp-song-button rsvp-song-button--remove" disabled={saving} aria-label={'Remove ' + song.title}
                  onClick={() => setSongs(current => current.filter(item => item.id !== song.id))}>Remove</button>
              </li>)}</ul>
            </div>}
            {party.songRequests && <p className="rsvp-hint">Your earlier song requests: {party.songRequests}</p>}
          </div>
        </div>
        {error && <p className="rsvp-error" role="alert">{error}</p>}
        <div className="rsvp-actions">
          <button type="button" className="rsvp-button rsvp-button-secondary" disabled={saving} onClick={close}>Cancel</button>
          <button className="rsvp-button" disabled={saving}>{saving ? 'Saving…' : 'Save RSVP'}</button>
        </div>
      </form>
    </dialog>
  );
}

function SongLink({ song }: { song: Song }) {
  return <a className="rsvp-song-details" href={'https://open.spotify.com/track/' + song.id} target="_blank" rel="noreferrer">
    <span className="rsvp-song-title">{song.title}</span>
    <span className="rsvp-song-artist">{song.artists}</span>
  </a>;
}
