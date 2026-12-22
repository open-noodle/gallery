import { supporterManager } from '#lib/gallery/supporter/supporter-manager.svelte.ts';
import { authManager } from '#lib/managers/auth-manager.svelte.ts';
import { factory } from '#test/unit/factories.ts';
import { test } from '#test/unit/fixtures.ts';
import { resetAuth } from '#test/unit/gallery-auth.ts';
import type { SupporterStateResponseDto } from '@immich/sdk';
import { afterEach, beforeEach, describe, expect } from 'vitest';
import { render } from 'vitest-browser-svelte';
import { page } from 'vitest/browser';
import PurchaseInfo from './PurchaseInfo.svelte';

// The fork points Immich's buy button at the Discord invite. The supporter corner replaces it wherever the
// supporter programme is on, so the corner carries one ask, not two (specs/2026-12-21-supporter-program-design.md).
const state = { card: 'big', badge: 'none', checkoutUrl: 'https://supporter.example' } as SupporterStateResponseDto;
const button = () => page.getByRole('button', { name: /Gallery|Immich/ });

describe('PurchaseInfo with the supporter programme', () => {
  beforeEach(() => {
    supporterManager.reset();
    authManager.setUser(factory.user({ createdAt: '2020-01-01T00:00:00.000Z', license: null }));
    authManager.setPreferences(
      factory.preferences({ purchase: { hideBuyButtonUntil: '2020-01-01T00:00:00.000Z', showSupportBadge: false } }),
    );
  });
  afterEach(() => resetAuth());

  test('hides the Discord button while the programme is on', async ({ api, settle }) => {
    api.on({ getSupporterState: () => ({ status: 200, json: state }) });
    await render(PurchaseInfo);
    await settle();
    await expect.element(button()).not.toBeInTheDocument();
  });

  test('keeps the Discord button where the programme is off (404)', async ({ api, settle }) => {
    api.on({ getSupporterState: () => ({ status: 404, json: { message: 'Not found', statusCode: 404 } }) });
    await render(PurchaseInfo);
    await settle();
    await expect.element(button()).toBeInTheDocument();
  });
});
