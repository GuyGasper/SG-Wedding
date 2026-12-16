import { test, expect } from '@playwright/test';

// Test fixture only: the real public registry URL is runtime API configuration.
const registryUrl = 'https://www.theknot.com/us/test-couple-oct-2027/registry';

for (const [name, features] of [
  ['disabled', { registryUiEnabled: false, rsvpUiEnabled: false, registryUrl }],
  ['absent from an older API', { rsvpUiEnabled: true, registryUrl }],
  ['not a boolean', { registryUiEnabled: 'true', registryUrl }],
] as const) {
  test(`registry stays hidden when its flag is ${name}`, async ({ page }) => {
    const registryRequests: string[] = [];
    page.on('request', request => {
      if (/myregistry\.com|theknot\.com|\/api\/registry\/gifts/.test(request.url())) registryRequests.push(request.url());
    });
    await page.route('**/api/features', route => route.fulfill({ json: features }));
    await page.goto('/registry/');
    await expect(page).toHaveURL('/');
    await expect(page.locator('a[href="/registry"]')).toHaveCount(0);
    await expect(page.locator('a[href*="theknot.com"]')).toHaveCount(0);
    await page.goto('/faq');
    await expect(page.getByText('Yes, there will be a wedding registry. It will be added to this site when invitations are sent out.', { exact: true })).toBeVisible();
    await expect(page.getByRole('link', { name: 'View our registry' })).toHaveCount(0);
    expect(registryRequests).toEqual([]);
  });
}

test('registry fails closed when feature configuration cannot load', async ({ page }) => {
  await page.route('**/api/features', route => route.fulfill({ status: 503 }));
  await page.goto('/registry');
  await expect(page).toHaveURL('/');
  await expect(page.locator('a[href="/registry"]')).toHaveCount(0);
});

test('enabled registry links to The Knot and keeps responsive navigation', async ({ page, viewport }) => {
  await page.route('**/api/features', route => route.fulfill({ json: { registryUiEnabled: true, registryUrl } }));
  await page.goto('/registry');
  const main = page.getByRole('main', { name: 'Gift registry' });
  await expect(main.getByRole('heading', { name: 'Registry', exact: true })).toBeVisible();
  await expect(main.getByRole('heading', { name: 'The Knot', exact: true })).toBeVisible();
  const logo = main.getByRole('img', { name: 'The Knot', exact: true });
  await expect(logo).toHaveAttribute('src', '/images/the-knot-wordmark.svg');
  await expect.poll(() => logo.evaluate(image => (image as HTMLImageElement).complete && (image as HTMLImageElement).naturalWidth > 0)).toBe(true);
  const link = main.getByRole('link', { name: 'View our registry on The Knot (opens in a new tab)' });
  await expect(link).toBeVisible();
  await expect(link).toHaveAttribute('href', registryUrl);
  await expect(link).toHaveAttribute('target', '_blank');
  await expect(link).toHaveAttribute('rel', 'noopener noreferrer');
  await expect(main.getByText('Opens The Knot in a new tab.')).toHaveCount(0);
  await expect(main.getByRole('status')).toHaveCount(0);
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
  await page.screenshot({ path: test.info().outputPath('registry-the-knot.png'), fullPage: true });
});

for (const [name, url] of [['missing', undefined], ['null', null], ['not a string', 123]] as const) {
  test(`an enabled but unconfigured registry has no broken link when its URL is ${name}`, async ({ page }) => {
    await page.route('**/api/features', route => route.fulfill({ json: { registryUiEnabled: true, registryUrl: url } }));
    await page.goto('/registry');
    const main = page.getByRole('main', { name: 'Gift registry' });
    await expect(main.getByRole('status')).toHaveText('Our gift list is coming together. Please check back soon.');
    await expect(main.getByRole('link')).toHaveCount(0);
  });
}

test('opening the page never loads or polls a gift provider', async ({ page }) => {
  const registryRequests: string[] = [];
  page.on('request', request => {
    if (/myregistry\.com|theknot\.com|\/api\/registry\/gifts/.test(request.url())) registryRequests.push(request.url());
  });
  await page.clock.install();
  await page.route('**/api/features', route => route.fulfill({ json: { registryUiEnabled: true, registryUrl } }));
  await page.goto('/registry');
  await expect(page.getByRole('heading', { name: 'The Knot', exact: true })).toBeVisible();
  await page.clock.fastForward(120_000);
  expect(registryRequests).toEqual([]);
  await expect(page.getByRole('searchbox')).toHaveCount(0);
  await expect(page.getByRole('checkbox')).toHaveCount(0);
  await expect(page.locator('a[href*="myregistry.com"]')).toHaveCount(0);
});

test('registry and RSVP can both appear without changing navigation order', async ({ page, viewport }) => {
  await page.route('**/api/features', route => route.fulfill({ json: { registryUiEnabled: true, rsvpUiEnabled: true, registryUrl } }));
  await page.goto('/registry');
  await expect(page.getByRole('main', { name: 'Gift registry' })).toBeVisible();
  if ((viewport?.width ?? 1280) < 768) await page.getByRole('button', { name: 'Open navigation menu' }).click();
  await expect(page.getByRole('navigation').getByRole('link')).toHaveText([
    'Home', 'Details', 'RSVP', 'Registry', 'Travel and Accommodation', 'Wedding Party', 'FAQ',
  ]);
});

test('FAQ links to the registry only when enabled', async ({ page }) => {
  await page.route('**/api/features', route => route.fulfill({ json: { registryUiEnabled: true, registryUrl } }));
  await page.goto('/faq');
  const link = page.getByRole('link', { name: 'View our registry' });
  await expect(link).toHaveAttribute('href', '/registry');
  await expect(link).not.toHaveAttribute('target');
  await link.click();
  await expect(page).toHaveURL('/registry');
  await expect(page.getByRole('main', { name: 'Gift registry' })).toBeVisible();
});
