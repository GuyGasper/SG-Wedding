import { test, expect } from '@playwright/test';

const registryUrl = 'https://www.myregistry.com/wedding-registry/guy-gasper-and-sarah-eisenman-wauwatosa-wi/5848991';
const emptyList = { gifts: [], cashGifts: [], linkedRegistryCount: 0, checkedAt: '2026-12-15T12:00:00Z', stale: false };
const giftList = {
  ...emptyList,
  gifts: [
    { id: 'gift-1', title: 'Dinnerware set', store: 'Crate & Barrel', imageUrl: 'https://images.example/dishes.svg', price: 120, currency: 'USD', desired: 1, received: 0, status: 'AVAILABLE', favorite: true, purchaseUrl: 'https://www.myregistry.com/Visitors/Giftlist/PurchaseAssistant.aspx?registryId=5848991&giftId=1' },
    { id: 'gift-2', title: 'Linen napkins', store: 'Amazon', imageUrl: null, price: 30, currency: 'USD', desired: 4, received: 2, status: 'PARTIALLY_PURCHASED', favorite: false, purchaseUrl: 'https://www.myregistry.com/Visitors/Giftlist/PurchaseAssistant.aspx?registryId=5848991&giftId=2' },
    { id: 'gift-3', title: 'Coffee maker', store: 'Amazon', imageUrl: null, price: 95, currency: 'USD', desired: 1, received: 0, status: 'PURCHASED', favorite: false, purchaseUrl: registryUrl },
    { id: 'gift-4', title: 'Linen bedding', store: 'Crate & Barrel', imageUrl: null, price: null, currency: 'USD', desired: 1, received: 0, status: 'UNAVAILABLE', favorite: false, purchaseUrl: registryUrl },
  ],
  cashGifts: [{ id: 'cash-0', title: 'Honeymoon fund', purchasedAmount: 150, amountLimit: 1000, currency: 'USD', contributeUrl: 'https://www.myregistry.com/Visitors/Cash/Example' }],
};

test.beforeEach(async ({ page }) => {
  await page.route('**/api/registry/gifts', route => route.fulfill({ json: emptyList }));
  await page.route('https://images.example/**', route => route.fulfill({ contentType: 'image/svg+xml', body: '<svg xmlns="http://www.w3.org/2000/svg" width="240" height="240" viewBox="0 0 240 240"><rect width="240" height="240" fill="#f5f3ed"/><circle cx="120" cy="120" r="72" fill="#eee9dc" stroke="#899279" stroke-width="2"/><circle cx="120" cy="120" r="54" fill="#fff" stroke="#899279"/></svg>' }));
});

for (const [name, features] of [
  ['disabled', { registryUiEnabled: false, rsvpUiEnabled: false }],
  ['absent from an older API', { rsvpUiEnabled: true }],
  ['not a boolean', { registryUiEnabled: 'true' }],
] as const) {
  test(`registry stays hidden when its flag is ${name}`, async ({ page }) => {
    const providerRequests: string[] = [];
    page.on('request', request => { if (request.url().includes('myregistry.com') || request.url().includes('/api/registry/gifts')) providerRequests.push(request.url()); });
    await page.route('**/api/features', route => route.fulfill({ json: features }));
    await page.goto('/registry/');
    await expect(page).toHaveURL('/');
    await expect(page.locator('a[href="/registry"]')).toHaveCount(0);
    await expect(page.locator('a[href*="myregistry.com"]')).toHaveCount(0);
    await page.goto('/faq');
    await expect(page.getByText('Yes, there will be a wedding registry. It will be added to this site when invitations are sent out.', { exact: true })).toBeVisible();
    await expect(page.getByRole('link', { name: 'View our registry' })).toHaveCount(0);
    expect(providerRequests).toEqual([]);
  });
}

test('registry fails closed when feature configuration cannot load', async ({ page }) => {
  await page.route('**/api/features', route => route.fulfill({ status: 503 }));
  await page.goto('/registry');
  await expect(page).toHaveURL('/');
  await expect(page.locator('a[href="/registry"]')).toHaveCount(0);
});

test('enabled registry uses the public guest link and responsive site navigation', async ({ page, viewport }) => {
  await page.route('**/api/features', route => route.fulfill({ json: { registryUiEnabled: true, rsvpUiEnabled: false } }));
  await page.goto('/registry');
  const main = page.getByRole('main', { name: 'Gift registry' });
  await expect(main.getByRole('heading', { name: 'Registry', exact: true })).toBeVisible();
  const link = main.getByRole('link', { name: 'View registry (opens in a new tab)' });
  await expect(link).toBeVisible();
  await expect(link).toHaveAttribute('href', registryUrl);
  await expect(link).toHaveAttribute('target', '_blank');
  await expect(link).toHaveAttribute('rel', 'noopener noreferrer');
  await expect(main.getByText('Our gift list is coming together. Please check back soon.')).toBeVisible();
  await expect(page.locator('iframe')).toHaveCount(0);
  await expect(page.locator('a[href="/rsvp"]')).toHaveCount(0);
  if ((viewport?.width ?? 1280) < 768) {
    await expect(page.locator('.mobile-current-page')).toHaveText('Registry');
    await expect(page.locator('.party-masthead')).toBeHidden();
    await page.getByRole('button', { name: 'Open navigation menu' }).click();
  }
  await expect(page.getByRole('navigation').getByRole('link', { name: 'Registry', exact: true })).toHaveAttribute('aria-current', 'page');
  if ((viewport?.width ?? 1280) < 768) await page.getByRole('button', { name: 'Close navigation menu' }).click();
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true);
  await page.screenshot({ path: test.info().outputPath('registry.png'), fullPage: true });
});

test('gift cards show provider purchase states and keep purchase links on MyRegistry', async ({ page }) => {
  await page.route('**/api/features', route => route.fulfill({ json: { registryUiEnabled: true } }));
  await page.route('**/api/registry/gifts', route => route.fulfill({ json: giftList }));
  await page.goto('/registry');
  const dish = page.getByRole('article', { name: 'Dinnerware set', exact: true });
  await expect(dish.getByText('Available', { exact: true })).toBeVisible();
  await expect(dish.getByText('$120.00')).toBeVisible();
  const buy = dish.getByRole('link', { name: 'View Dinnerware set on MyRegistry (opens in a new tab)' });
  await expect(buy).toHaveAttribute('href', giftList.gifts[0].purchaseUrl);
  await expect(buy).toHaveAttribute('target', '_blank');
  const partial = page.getByRole('article', { name: 'Linen napkins' });
  await expect(partial.getByText('Partially purchased', { exact: true })).toBeVisible();
  await expect(partial.getByText('2 of 4 purchased')).toBeVisible();
  const purchased = page.getByRole('article', { name: 'Coffee maker' });
  await expect(purchased.getByRole('button', { name: 'Purchased', exact: true })).toBeDisabled();
  await expect(purchased.getByText('0 of 1 purchased')).toHaveCount(0);
  await expect(page.getByRole('article', { name: 'Linen bedding' }).getByRole('button')).toBeDisabled();
  await expect(page.getByRole('article', { name: 'Honeymoon fund' }).getByText('$150.00 of $1,000.00 contributed')).toBeVisible();
  await expect(page.getByText('Last checked')).toBeVisible();
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true);
  await page.screenshot({ path: test.info().outputPath('registry-gifts.png'), fullPage: true });
});

test('gift search and availability filter work together', async ({ page }) => {
  await page.route('**/api/features', route => route.fulfill({ json: { registryUiEnabled: true } }));
  await page.route('**/api/registry/gifts', route => route.fulfill({ json: giftList }));
  await page.goto('/registry');
  const search = page.getByRole('searchbox', { name: 'Find a gift' });
  await search.fill('Amazon');
  await expect(page.getByRole('article')).toHaveCount(2);
  await page.getByRole('checkbox', { name: 'Show available gifts' }).check();
  await expect(page.getByRole('article')).toHaveCount(1);
  await expect(page.getByRole('heading', { name: 'Linen napkins' })).toBeVisible();
  await search.fill('Coffee maker');
  await expect(page.getByText('No matching gifts. Try another search or show all gifts.')).toBeVisible();
  await page.getByRole('checkbox', { name: 'Show available gifts' }).uncheck();
  await expect(page.getByRole('heading', { name: 'Coffee maker' })).toBeVisible();
});

test('refresh updates purchase status without leaving the page', async ({ page }) => {
  let calls = 0;
  await page.route('**/api/features', route => route.fulfill({ json: { registryUiEnabled: true } }));
  await page.route('**/api/registry/gifts', route => {
    calls++;
    return route.fulfill({ json: { ...giftList, gifts: [{ ...giftList.gifts[0], status: calls > 1 ? 'PURCHASED' : 'AVAILABLE', received: calls > 1 ? 1 : 0 }] } });
  });
  await page.goto('/registry');
  await expect(page.getByRole('link', { name: 'View Dinnerware set on MyRegistry (opens in a new tab)' })).toBeVisible();
  await page.getByRole('button', { name: 'Refresh gifts' }).click();
  await expect(page.getByRole('button', { name: 'Purchased', exact: true })).toBeDisabled();
  expect(calls).toBe(2);
  await expect(page).toHaveURL('/registry');
});

test('an open page checks for updates every minute', async ({ page }) => {
  let calls = 0;
  await page.clock.install();
  await page.route('**/api/features', route => route.fulfill({ json: { registryUiEnabled: true } }));
  await page.route('**/api/registry/gifts', route => { calls++; return route.fulfill({ json: giftList }); });
  await page.goto('/registry');
  await expect(page.getByRole('heading', { name: 'Dinnerware set' })).toBeVisible();
  expect(calls).toBe(1);
  await page.clock.fastForward(60_000);
  await expect.poll(() => calls).toBe(2);
});

test('a failed refresh preserves the last known list with an explicit warning', async ({ page }) => {
  let calls = 0;
  await page.route('**/api/features', route => route.fulfill({ json: { registryUiEnabled: true } }));
  await page.route('**/api/registry/gifts', route => ++calls === 1 ? route.fulfill({ json: giftList }) : route.fulfill({ status: 503 }));
  await page.goto('/registry');
  await expect(page.getByRole('heading', { name: 'Dinnerware set' })).toBeVisible();
  const checkedAt = await page.locator('.registry-freshness time').getAttribute('datetime');
  await page.getByRole('button', { name: 'Refresh gifts' }).click();
  await expect(page.getByText('We couldn’t check for updates. These details may have changed.')).toBeVisible();
  await expect(page.getByRole('heading', { name: 'Dinnerware set' })).toBeVisible();
  await expect(page.locator('.registry-freshness time')).toHaveAttribute('datetime', checkedAt!);
  await expect(page.getByText('Our gift list is coming together. Please check back soon.')).toHaveCount(0);
});

test('initial outages offer retry and a provider link rather than an empty gift list', async ({ page }) => {
  let calls = 0;
  await page.route('**/api/features', route => route.fulfill({ json: { registryUiEnabled: true } }));
  await page.route('**/api/registry/gifts', route => ++calls === 1 ? route.fulfill({ status: 503 }) : route.fulfill({ json: giftList }));
  await page.goto('/registry');
  await expect(page.getByText('Our gift list is temporarily unavailable here.')).toBeVisible();
  await expect(page.getByRole('link', { name: 'Check the latest on MyRegistry' })).toHaveAttribute('href', registryUrl);
  await page.getByRole('button', { name: 'Refresh gifts' }).click();
  await expect(page.getByRole('heading', { name: 'Dinnerware set' })).toBeVisible();
  await expect(page.getByText('Our gift list is temporarily unavailable here.')).toHaveCount(0);
});

test('stale provider data and additional linked store registries are identified', async ({ page }) => {
  await page.route('**/api/features', route => route.fulfill({ json: { registryUiEnabled: true } }));
  await page.route('**/api/registry/gifts', route => route.fulfill({ json: { ...giftList, stale: true, linkedRegistryCount: 1 } }));
  await page.goto('/registry');
  await expect(page.getByText('We couldn’t check for updates. These details may have changed.')).toBeVisible();
  await expect(page.getByText('More store registries are available on')).toBeVisible();
  await expect(page.locator('.registry-freshness')).toContainText('updates delayed');
});

test('registry and RSVP can both appear without changing navigation order', async ({ page, viewport }) => {
  await page.route('**/api/features', route => route.fulfill({ json: { registryUiEnabled: true, rsvpUiEnabled: true } }));
  await page.goto('/registry');
  await expect(page.getByRole('main', { name: 'Gift registry' })).toBeVisible();
  if ((viewport?.width ?? 1280) < 768) await page.getByRole('button', { name: 'Open navigation menu' }).click();
  await expect(page.getByRole('navigation').getByRole('link')).toHaveText([
    'Home', 'RSVP', 'Details', 'Travel and Accommodation', 'Wedding Party', 'FAQ', 'Registry',
  ]);
});

test('FAQ links to the registry only when enabled', async ({ page }) => {
  await page.route('**/api/features', route => route.fulfill({ json: { registryUiEnabled: true } }));
  await page.goto('/faq');
  const link = page.getByRole('link', { name: 'View our registry' });
  await expect(link).toHaveAttribute('href', '/registry');
  await expect(link).not.toHaveAttribute('target');
  await link.click();
  await expect(page).toHaveURL('/registry');
  await expect(page.getByRole('main', { name: 'Gift registry' })).toBeVisible();
});
