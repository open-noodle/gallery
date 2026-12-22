import { type LoginResponseDto } from '@immich/sdk';
import { expect, test } from '@playwright/test';
import { utils } from 'src/utils.js';
import {
  addMonths,
  dateToDay,
  dayToDate,
  encodeKey,
  monthsFor,
} from '../../../../server/src/gallery/utils/supporter-key.js';

// The supporter happy path (specs/2026-12-21-supporter-program-design.md). The checkout service is stubbed by route
// interception: it signs a key with the test-only signing key 255, whose public half is in e2e/docker-compose.yml,
// and forwards to <returnUrl>/supporter#key=…, as the real thanks page does.
const CHECKOUT = 'http://supporter.test/checkout';
const TEST_SIGNING_KEY = 'MC4CAQAwBQYDK2VwBCIEICfWN+kChfFoDYaJJlIUjfjQ0zZMjL/eo0WVT34P1h84';

const signKey = async (months: number) => {
  const privateKey = await crypto.subtle.importKey(
    'pkcs8',
    Uint8Array.from(atob(TEST_SIGNING_KEY), (c) => c.codePointAt(0)!),
    { name: 'Ed25519' },
    false,
    ['sign'],
  );
  return encodeKey(
    {
      version: 1,
      signingKeyId: 255,
      issuedDay: dateToDay(new Date()),
      months,
      design: 'A',
      flower: 0,
      keyId: crypto.getRandomValues(new Uint8Array(8)),
    },
    privateKey,
  );
};

const longDate = (date: Date) =>
  date.toLocaleDateString('en-US', { day: 'numeric', month: 'long', year: 'numeric', timeZone: 'UTC' });

test.describe('supporter', () => {
  let admin: LoginResponseDto;
  let member: LoginResponseDto;

  test.beforeAll(async () => {
    utils.initSdk();
    await utils.resetDatabase();
    admin = await utils.adminSetup();
    member = await utils.userSetup(admin.accessToken, {
      email: 'member@immich.cloud',
      name: 'Member',
      password: 'password',
    });
    // Past the first two quiet weeks, so the big card shows.
    const client = await utils.connectDatabase();
    for (const user of [admin, member]) {
      await client.query(
        `INSERT INTO "supporter_view" ("userId", "firstSeenAt", "design", "flower")
         VALUES ($1, now() - interval '30 days', 'A', 0)`,
        [user.userId],
      );
    }
  });

  test('giving €10 makes the whole Gallery a supporter for two months', async ({ context, page }) => {
    let posted: Record<string, string> = {};
    await page.route(CHECKOUT, async (route) => {
      posted = Object.fromEntries(new URLSearchParams(route.request().postData() ?? ''));
      const key = await signKey(monthsFor(Number(posted.amount)));
      await route.fulfill({
        status: 200,
        contentType: 'text/html',
        body: `<script>location.href = ${JSON.stringify(`${posted.returnUrl}/supporter#key=${key}`)}</script>`,
      });
    });

    await utils.setAuthCookies(context, admin.accessToken);
    await page.goto('/photos');
    await page.getByRole('link', { name: /Support Gallery/ }).click();
    await expect(page).toHaveURL(/\/supporter$/);
    await expect(page.getByRole('button', { name: /^€10 / })).toHaveAttribute('aria-pressed', 'true');
    await page.getByRole('button', { name: /^Give €10/ }).click();

    await expect(page.getByRole('heading', { name: 'Thank you', exact: true })).toBeVisible();
    expect(posted).toMatchObject({ amount: '10', design: 'A', flower: '0' });
    expect(new URL(page.url()).hash).toBe('');

    const expected = longDate(addMonths(dayToDate(dateToDay(new Date())), 2));
    await page.getByRole('button', { name: 'Back to my photos' }).click();
    const pill = page.getByRole('link', { name: /^Supporter\./ });
    await expect(pill).toHaveAttribute('title', `You're a supporter until ${expected}`);
    await expect(page.getByTestId('supporter-card-big')).toHaveCount(0);

    await context.clearCookies();
    await utils.setAuthCookies(context, member.accessToken);
    await page.goto('/photos');
    await expect(page.getByRole('link', { name: /^Supporter\./ })).toHaveAttribute(
      'title',
      `${admin.name} is a supporter until ${expected}`,
    );
  });
});
