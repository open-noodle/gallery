import { beforeEach, describe, expect, it, vi } from 'vitest';
import { render } from 'vitest-browser-svelte';
import { page } from 'vitest/browser';
import SpaceTabs from './space-tabs.svelte';

vi.mock('$app/state', () => ({ page: { url: new URL('https://gallery.test/spaces/s1') } }));
const flags = vi.hoisted(() => ({ map: true, familyTrees: true }));
vi.mock('#lib/managers/feature-flags-manager.svelte.js', () => ({ featureFlagsManager: { value: flags } }));

const base = { spaceId: 's1', photoCount: 1, albumCount: 0, memberCount: 1 };
const tab = () => page.getByTestId('space-tab-family').query();

describe('SpaceTabs family trees', () => {
  beforeEach(() => {
    flags.familyTrees = true;
  });

  it.each([
    { familyCount: 0, canAddFamilyTree: false, isOn: true, shown: false },
    { familyCount: 2, canAddFamilyTree: false, isOn: true, shown: true },
    { familyCount: 0, canAddFamilyTree: true, isOn: true, shown: true },
    { familyCount: 2, canAddFamilyTree: true, isOn: false, shown: false },
  ])('count $familyCount, may add $canAddFamilyTree, feature $isOn: $shown', async ({ isOn, shown, ...props }) => {
    flags.familyTrees = isOn;
    await render(SpaceTabs, { ...base, ...props });
    expect(tab() !== null).toBe(shown);
  });

  it('shows how many trees there are', async () => {
    await render(SpaceTabs, { ...base, familyCount: 7 });
    expect(tab()).toMatchTextContent('7');
  });
});
