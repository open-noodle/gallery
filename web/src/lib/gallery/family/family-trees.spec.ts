import { sdkMock } from '#lib/gallery/__mocks__/sdk.mock.ts';
import { FamilyTreeRole, type FamilyTreeSummaryResponseDto } from '@immich/sdk';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { render } from 'vitest-browser-svelte';
import { page } from 'vitest/browser';
import FamilyTreeModal from './FamilyTreeModal.svelte';
import FamilyTreesGrid from './FamilyTreesGrid.svelte';
import { loadSpaceFamilyCount } from './space-family-count.ts';

const flags = vi.hoisted(() => ({ familyTrees: true }));
vi.mock('#lib/managers/feature-flags-manager.svelte.js', () => ({
  featureFlagsManager: { value: flags, valueOrUndefined: flags },
}));

const summary = (rest: Partial<FamilyTreeSummaryResponseDto> = {}): FamilyTreeSummaryResponseDto =>
  ({
    id: 'tree-1',
    name: 'Marais family',
    role: FamilyTreeRole.Owner,
    spaces: [],
    users: [],
    sharedWithYou: false,
    peopleCount: 3,
    since: null,
    ...rest,
  }) as FamilyTreeSummaryResponseDto;
const props = { hrefOf: (id: string) => `/family/${id}`, onCreate: vi.fn(), description: 'why' };

describe('FamilyTreesGrid', () => {
  it('lists the trees it is given, each with its own link', async () => {
    const trees = [summary(), summary({ id: 'tree-2', name: 'Holt family' })];
    await render(FamilyTreesGrid, { ...props, trees, canCreate: true });
    const hrefs = page
      .getByTestId('family-tree-card')
      .elements()
      .map((card) => card.getAttribute('href'));
    expect(hrefs).toEqual(['/family/tree-1', '/family/tree-2']);
  });

  it('offers a new tree when there is none, to those who may make one', async () => {
    const view = await render(FamilyTreesGrid, { ...props, trees: [], canCreate: false });
    expect(page.getByTestId('family-trees-empty').element()).toBeInTheDocument();
    expect(page.getByRole('button', { name: 'family_new_tree' }).query()).toBeNull();
    await view.unmount();

    await render(FamilyTreesGrid, { ...props, trees: [], canCreate: true });
    expect(page.getByRole('button', { name: 'family_new_tree' }).query()).not.toBeNull();
  });

  it('calls a tree private only when its owner shares it with nobody', async () => {
    const view = await render(FamilyTreesGrid, { ...props, trees: [summary()], canCreate: true });
    expect(page.getByText('family_only_you').query()).not.toBeNull();
    await view.unmount();

    await render(FamilyTreesGrid, {
      ...props,
      trees: [summary({ role: FamilyTreeRole.Viewer, users: undefined, sharedWithYou: true })],
      canCreate: true,
    });
    expect(page.getByText('family_only_you').query()).toBeNull();
    expect(page.getByText('family_shared_with_you').query()).not.toBeNull();
  });
});

describe('loadSpaceFamilyCount', () => {
  beforeEach(() => {
    vi.resetAllMocks();
    flags.familyTrees = true;
  });

  it('counts the trees of a space', async () => {
    sdkMock.getFamilyTreeSpaceCount.mockResolvedValue({ count: 2 });
    await expect(loadSpaceFamilyCount('space-1')).resolves.toBe(2);
    expect(sdkMock.getFamilyTreeSpaceCount).toHaveBeenCalledWith({ spaceId: 'space-1' });
  });

  it('asks for nothing while the feature is off', async () => {
    flags.familyTrees = false;
    await expect(loadSpaceFamilyCount('space-1')).resolves.toBe(0);
    expect(sdkMock.getFamilyTreeSpaceCount).not.toHaveBeenCalled();
  });

  it('never rejects, so the space still opens', async () => {
    sdkMock.getFamilyTreeSpaceCount.mockRejectedValue({ status: 404 });
    await expect(loadSpaceFamilyCount('space-1')).resolves.toBe(0);
  });
});

describe('FamilyTreeModal', () => {
  beforeEach(() => {
    vi.resetAllMocks();
    sdkMock.createFamilyTree.mockResolvedValue({ id: 'tree' } as never);
  });

  const create = async (props: { space?: { id: string; name: string } }) => {
    const onClose = vi.fn();
    await render(FamilyTreeModal, { ...props, onClose });
    await page.getByRole('textbox').fill('Marais');
    await page.getByRole('button', { name: 'create' }).click();
    await expect.poll(() => onClose.mock.calls.length).toBe(1);
  };

  it('asks for a name only, and loads no spaces', async () => {
    await create({});
    expect(page.getByRole('radio').query()).toBeNull();
    expect(sdkMock.getAllSpaces).not.toHaveBeenCalled();
    expect(sdkMock.createFamilyTree).toHaveBeenCalledWith({
      familyTreeCreateDto: { name: 'Marais', spaceId: undefined },
    });
  });

  it('puts a tree made in a space into it, and says so', async () => {
    await create({ space: { id: 'space-1', name: 'Family' } });
    expect(sdkMock.createFamilyTree).toHaveBeenCalledWith({
      familyTreeCreateDto: { name: 'Marais', spaceId: 'space-1' },
    });
  });
});
