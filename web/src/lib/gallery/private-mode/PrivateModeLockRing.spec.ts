import { privateMode } from '#lib/gallery/private-mode/private-mode.svelte.ts';
import { privateModeState, type FakePrivateMode } from '#lib/gallery/private-mode/private-mode.test-helpers.svelte.ts';
import { flushSync } from 'svelte';
import { render } from 'vitest-browser-svelte';
import { page } from 'vitest/browser';
import PrivateModeLockRing from './PrivateModeLockRing.svelte';

vi.mock('#lib/gallery/private-mode/private-mode.svelte.ts', async (importOriginal) => {
  const { FakePrivateMode } = await import('#lib/gallery/private-mode/private-mode.test-helpers.svelte.ts');
  return {
    ...(await importOriginal<typeof import('#lib/gallery/private-mode/private-mode.svelte.ts')>()),
    privateMode: new FakePrivateMode(),
  };
});

const fake = privateMode as unknown as FakePrivateMode;
const CIRCUMFERENCE = 2 * Math.PI * 17;

const offset = (container: HTMLElement) =>
  Number(container.querySelector('[data-testid="private-mode-ring-progress"]')?.getAttribute('stroke-dashoffset'));

describe('PrivateModeLockRing', () => {
  it('shows nothing while locked, so nobody learns something is hidden', async () => {
    fake.reset(privateModeState());
    const { container } = await render(PrivateModeLockRing);

    expect(fake.load).toHaveBeenCalled();
    expect(container.querySelector('[data-testid="private-mode-lock-ring"]')).toBeNull();
  });

  it('shows nothing while private mode is off', async () => {
    fake.reset(privateModeState({ enabled: false, unlocked: true }));
    const { container } = await render(PrivateModeLockRing);
    expect(container.querySelector('[data-testid="private-mode-lock-ring"]')).toBeNull();
  });

  it('empties the ring as the unlock runs out', async () => {
    fake.reset(privateModeState({ unlocked: true }));
    fake.remainingMinutes = 15;
    const { container } = await render(PrivateModeLockRing);

    expect(offset(container)).toBeCloseTo(0);
    await expect.element(page.getByRole('button', { name: 'private_mode_unlocked_remaining' })).toBeVisible();

    fake.fraction = 0.25;
    fake.remainingMinutes = 4;
    flushSync();
    expect(offset(container)).toBeCloseTo(CIRCUMFERENCE * 0.75);

    fake.fraction = 0;
    flushSync();
    expect(offset(container)).toBeCloseTo(CIRCUMFERENCE);
  });

  it('keeps a full ring for "until I lock"', async () => {
    fake.reset(privateModeState({ unlocked: true, unlockMinutes: null }));
    const { container } = await render(PrivateModeLockRing);

    expect(offset(container)).toBeCloseTo(0);
    await expect.element(page.getByRole('button', { name: 'private_mode_unlocked_until_locked' })).toBeVisible();
  });

  it('locks when clicked', async () => {
    fake.reset(privateModeState({ unlocked: true, unlockMinutes: null }));
    await render(PrivateModeLockRing);

    await page.getByTestId('private-mode-lock-ring').click();
    expect(fake.lock).toHaveBeenCalled();
  });
});
