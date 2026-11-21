import { test, expect, Page } from '@playwright/test';

const code = 'ABCD-EFGH-JKLM';
const song = { id: '4uLU6hMCjMI75M1A2tKUQC', title: 'Dancing Queen', artists: 'ABBA', spotifyUrl: 'https://open.spotify.com/track/4uLU6hMCjMI75M1A2tKUQC' };
const party = {
  id: 'party-1', label: 'Gasper Family', invitedGuestCount: 2, submitted: false, revision: 0,
  allergyDietaryNotes: '', songRequests: '', requestedSongs: [], spotifySearchAvailable: true,
  members: [
    { id: 'guy', name: 'Guy Gasper', welcomePartyAttending: false, ceremonyReceptionAttending: false },
    { id: 'sarah', name: 'Sarah Eisenman', welcomePartyAttending: false, ceremonyReceptionAttending: false },
  ],
};

async function enabled(page: Page) {
  await page.route('**/api/features', route => route.fulfill({ json: { rsvpUiEnabled: true } }));
  await page.route('**/api/rsvp/lookup', route => {
    expect(route.request().method()).toBe('POST');
    expect(route.request().url()).not.toContain(code);
    return route.request().postDataJSON().inviteCode === code
      ? route.fulfill({ json: party })
      : route.fulfill({ status: 401, json: { message: 'Invitation code not recognized. Please check the code on your invitation.' } });
  });
}
async function openModal(page: Page) {
  await page.goto('/rsvp');
  await expect(page.getByRole('button', { name: 'RSVP', exact: true })).toHaveCount(0);
  await page.getByLabel('Invitation code', { exact: true }).fill(code);
  await page.getByRole('button', { name: 'Find my party' }).click();
  await expect(page.getByRole('status')).toHaveText('Gasper Family');
  await page.getByRole('button', { name: 'RSVP', exact: true }).click();
  await expect(page.getByRole('dialog')).toBeVisible();
}

test('feature flag hides RSVP navigation and direct routes', async ({ page }) => {
  await page.route('**/api/features', route => route.fulfill({ json: { rsvpUiEnabled: false } }));
  await page.goto('/rsvp');
  await expect(page).toHaveURL('/');
  await expect(page.locator('a[href="/rsvp"]')).toHaveCount(0);
  await expect(page.getByLabel('Invitation code', { exact: true })).toHaveCount(0);
});

test('feature service failures keep RSVP hidden', async ({ page }) => {
  await page.route('**/api/features', route => route.fulfill({ status: 503 }));
  await page.goto('/rsvp');
  await expect(page).toHaveURL('/');
  await expect(page.locator('a[href="/rsvp"]')).toHaveCount(0);
});

test('RSVP controls only appear for a valid party and editing clears the party', async ({ page }) => {
  await enabled(page); await page.goto('/rsvp');
  await page.getByLabel('Invitation code', { exact: true }).fill('WRONG');
  await page.getByRole('button', { name: 'Find my party' }).click();
  await expect(page.getByRole('alert')).toContainText('not recognized');
  await expect(page.locator('.rsvp-party-row')).toHaveCount(0);
  await page.getByLabel('Invitation code', { exact: true }).fill(code);
  await page.getByRole('button', { name: 'Find my party' }).click();
  await expect(page.getByRole('button', { name: 'RSVP', exact: true })).toBeEnabled();
  const name = await page.getByRole('status').boundingBox();
  const action = await page.getByRole('button', { name: 'RSVP', exact: true }).boundingBox();
  const form = await page.locator('.invitation-code-form').boundingBox();
  expect(name && action && form).toBeTruthy();
  expect(action!.x).toBeGreaterThanOrEqual(name!.x + name!.width);
  expect(Math.abs((action!.y + action!.height / 2) - (name!.y + name!.height / 2))).toBeLessThan(2);
  expect(name!.y).toBeGreaterThan(form!.y + form!.height);
  await page.getByLabel('Invitation code', { exact: true }).fill('DIFFERENT');
  await expect(page.locator('.rsvp-party-row')).toHaveCount(0);
});

test('modal submits independent event choices, dietary notes and Spotify songs', async ({ page }) => {
  await enabled(page);
  await page.route('**/api/rsvp/songs?*', route => {
    expect(route.request().headers()['authorization']).toBe('Bearer ' + code);
    return route.fulfill({ json: [song] });
  });
  let saved: any;
  await page.route('**/api/rsvp', route => {
    expect(route.request().method()).toBe('PUT');
    expect(route.request().headers()['authorization']).toBe('Bearer ' + code);
    saved = route.request().postDataJSON();
    return route.fulfill({ json: { ...party, submitted: true, revision: 1, allergyDietaryNotes: saved.allergyDietaryNotes, requestedSongs: saved.requestedSongs,
      members: party.members.map(member => ({ ...member, ...saved.members.find((item: any) => item.inviteeId === member.id) })) } });
  });
  await openModal(page);
  const welcome = page.getByRole('group', { name: /Welcome Party/ });
  const ceremony = page.getByRole('group', { name: 'Who will be attending the Ceremony & Reception from your group?' });
  await welcome.getByLabel('Guy Gasper').check();
  await ceremony.getByLabel('Sarah Eisenman').check();
  await page.getByLabel('Do you have any food allergies or dietary restrictions?').fill('Sarah: vegetarian');
  await page.getByRole('searchbox').fill('ABBA');
  await page.getByRole('button', { name: 'Add Dancing Queen' }).click();
  await expect(page.getByRole('list', { name: 'Selected song requests' })).toContainText('Dancing Queen');
  expect(await page.getByRole('dialog').evaluate(el => el.scrollWidth <= el.clientWidth)).toBe(true);
  await page.screenshot({ path: test.info().outputPath('rsvp-modal.png'), fullPage: true });
  await page.getByRole('button', { name: 'Save RSVP' }).click();
  await expect(page.getByRole('dialog')).toHaveCount(0);
  await expect(page.getByText('Thank you! Your party’s RSVP has been saved.')).toBeVisible();
  expect(saved).toMatchObject({ revision: 0, allergyDietaryNotes: 'Sarah: vegetarian', requestedSongs: [song], members: [
    { inviteeId: 'guy', welcomePartyAttending: true, ceremonyReceptionAttending: false },
    { inviteeId: 'sarah', welcomePartyAttending: false, ceremonyReceptionAttending: true },
  ] });
  expect(await page.evaluate(() => window.localStorage.length)).toBe(0);
  await page.route('**/api/rsvp/lookup', route => route.fulfill({ json: {
    ...party, submitted: true, revision: 1, allergyDietaryNotes: saved.allergyDietaryNotes, requestedSongs: saved.requestedSongs,
    members: party.members.map(member => ({ ...member, ...saved.members.find((item: any) => item.inviteeId === member.id) })),
  } }));
  await page.getByRole('button', { name: 'Update RSVP' }).click();
  await expect(welcome.getByLabel('Guy Gasper')).toBeChecked();
  await expect(ceremony.getByLabel('Guy Gasper')).not.toBeChecked();
  await expect(page.getByLabel('Do you have any food allergies or dietary restrictions?')).toHaveValue('Sarah: vegetarian');
});

test('Enter in Spotify search never submits the RSVP or discards the draft', async ({ page }) => {
  await enabled(page);
  let saves = 0;
  await page.route('**/api/rsvp', route => {
    saves++;
    return route.fulfill({ json: { ...party, submitted: true, revision: 1 } });
  });
  await page.route('**/api/rsvp/songs?*', route => route.fulfill({ json: [song] }));
  await openModal(page);
  await page.getByRole('group').first().getByLabel('Guy Gasper').check();
  const notes = page.getByLabel('Do you have any food allergies or dietary restrictions?');
  await notes.fill('Keep my draft');
  const search = page.getByRole('searchbox');
  await search.fill('ABBA');
  await search.press('Enter');
  await expect(page.getByRole('list', { name: 'Spotify search results' })).toBeVisible();
  await search.press('Enter');
  await expect(page.getByRole('dialog')).toBeVisible();
  await expect(notes).toHaveValue('Keep my draft');
  await expect(page.getByRole('group').first().getByLabel('Guy Gasper')).toBeChecked();
  expect(saves).toBe(0);
  await page.getByRole('button', { name: 'Save RSVP' }).click();
  await expect(page.getByRole('dialog')).toHaveCount(0);
  expect(saves).toBe(1);
});

test('cancel and Escape discard edits and return focus', async ({ page }) => {
  await enabled(page); await openModal(page);
  let saves = 0;
  await page.route('**/api/rsvp', route => { saves++; return route.fulfill({ json: party }); });
  await page.getByRole('group').first().getByLabel('Guy Gasper').check();
  await page.getByRole('button', { name: 'Cancel', exact: true }).click();
  await expect(page.getByRole('button', { name: 'RSVP', exact: true })).toBeFocused();
  await page.getByRole('button', { name: 'RSVP', exact: true }).click();
  await expect(page.getByRole('group').first().getByLabel('Guy Gasper')).not.toBeChecked();
  await page.keyboard.press('Escape');
  await expect(page.getByRole('dialog')).toHaveCount(0);
  expect(saves).toBe(0);
});

test('song search failures allow saving and stale saves keep the draft', async ({ page }) => {
  await enabled(page);
  await page.route('**/api/rsvp/songs?*', route => route.fulfill({ status: 503, json: { message: 'Spotify search is temporarily unavailable. You can still save your RSVP and add songs later.' } }));
  await page.route('**/api/rsvp', route => route.fulfill({ status: 409, json: { message: "Your party's RSVP has changed. Reopen the form to see the latest response." } }));
  await openModal(page);
  await page.getByRole('searchbox').fill('ABBA');
  await expect(page.getByRole('dialog').getByRole('status')).toContainText('temporarily unavailable');
  await page.getByLabel('Do you have any food allergies or dietary restrictions?').fill('Keep this draft');
  await page.getByRole('button', { name: 'Save RSVP' }).click();
  await expect(page.getByRole('alert')).toContainText('RSVP has changed');
  await expect(page.getByLabel('Do you have any food allergies or dietary restrictions?')).toHaveValue('Keep this draft');
});
