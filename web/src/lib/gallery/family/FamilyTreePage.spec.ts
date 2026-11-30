import { sdkMock } from '#lib/gallery/__mocks__/sdk.mock.ts';
import { FamilyOperationType, FamilyTreeRole, type FamilyTreeResponseDto } from '@immich/sdk';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { render } from 'vitest-browser-svelte';
import { page, userEvent } from 'vitest/browser';
import { goto } from '$app/navigation';
import FamilyTreePage from './FamilyTreePage.svelte';
import { familyTree } from './family.test-helpers.ts';

vi.mock('$app/navigation', () => ({
  goto: vi.fn(),
  beforeNavigate: vi.fn(),
  afterNavigate: vi.fn(),
  onNavigate: vi.fn(),
  invalidate: vi.fn(),
  invalidateAll: vi.fn(),
  refreshAll: vi.fn(),
  preloadData: vi.fn(),
  preloadCode: vi.fn(),
  pushState: vi.fn(),
  replaceState: vi.fn(),
  disableScrollHandling: vi.fn(),
}));
vi.mock(
  '#lib/components/layouts/UserPageLayout.svelte',
  () => import('#lib/gallery/__mocks__/family-layout.stub.svelte'),
);

const three = (role: FamilyTreeRole) =>
  familyTree({
    people: ['anna', 'bram', 'cleo'],
    couples: [['anna', 'bram']],
    parents: { cleo: ['anna', 'bram'] },
    role,
  });
const show = async (tree: FamilyTreeResponseDto) => {
  // The page reloads the tree when the window gets focus.
  sdkMock.getFamilyTree.mockResolvedValue(tree);
  const view = await render(FamilyTreePage, { tree });
  await expect.poll(() => page.getByTestId('family-tree-page').query()).not.toBeNull();
  return view;
};
const person = (name: string) => page.getByTestId('family-member').filter({ hasText: name });
const open = async (name: string) => {
  await expect.element(person(name)).toBeInTheDocument();
  (person(name).element() as HTMLElement).click();
};
/** Press on one person and move over another, without letting go. */
const press = (source: Element, isReleased: boolean) => {
  const at = (element: Element) => {
    const box = element.getBoundingClientRect();
    return { clientX: box.left + box.width / 2, clientY: box.top + 20 };
  };
  const fire = (type: string, point: { clientX: number; clientY: number }) =>
    source.dispatchEvent(
      new PointerEvent(type, { bubbles: true, cancelable: true, button: 0, buttons: 1, pointerId: 1, ...point }),
    );
  const start = at(source);
  fire('pointerdown', start);
  fire('pointermove', { clientX: start.clientX + 20, clientY: start.clientY + 5 });
  fire('pointermove', at(person('Anna').element()));
  fire('pointermove', at(person('Anna').element()));
  if (isReleased) {
    fire('pointerup', at(person('Anna').element()));
  }
};
/** Press on Cleo and move over Anna, without letting go. */
const dragCleoOverAnna = () => press(person('Cleo').element(), false);
const dropOnAnna = (source: Element) => press(source, true);

describe('FamilyTreePage', () => {
  beforeEach(() => {
    vi.resetAllMocks();
    sdkMock.getFamilyTreePeople.mockResolvedValue([]);
    sdkMock.getFamilyTreeCandidates.mockResolvedValue([]);
  });

  it('shows a viewer the tree and nothing that changes it', async () => {
    await show(three(FamilyTreeRole.Viewer));
    await expect.element(person('Cleo')).toBeInTheDocument();
    await open('Cleo');
    await expect.element(page.getByTestId('family-details')).toBeInTheDocument();

    expect(page.getByTestId('family-people-list').query()).toBeNull();
    for (const name of ['undo', 'family_add_person', 'share', 'family_remove_person', 'family_open_here']) {
      expect(page.getByRole('button', { name }).query(), name).toBeNull();
    }
    expect(page.getByTestId('family-details').element().querySelectorAll('input, textarea, select')).toHaveLength(0);
    expect(sdkMock.getFamilyTreePeople).not.toHaveBeenCalled();
  });

  it('lets an editor drag people, and a viewer not', async () => {
    const editor = await show(three(FamilyTreeRole.Editor));
    dragCleoOverAnna();
    await expect.element(page.getByTestId('family-drop-sentence')).toBeInTheDocument();
    await editor.unmount();

    await show(three(FamilyTreeRole.Viewer));
    dragCleoOverAnna();
    await new Promise((resolve) => setTimeout(resolve, 100));
    expect(page.getByTestId('family-drop-sentence').query()).toBeNull();
    expect(sdkMock.changeFamilyTree).not.toHaveBeenCalled();
  });

  it('offers sharing to the owner only', async () => {
    const editor = await show(three(FamilyTreeRole.Editor));
    expect(page.getByRole('button', { name: 'share' }).query()).toBeNull();
    await editor.unmount();
    await show(three(FamilyTreeRole.Owner));
    await expect.element(page.getByRole('button', { name: 'share' })).toBeInTheDocument();
  });

  it('says how to begin in an empty tree', async () => {
    await show(familyTree({ people: [] }));
    await expect.element(page.getByText('family_empty_title')).toBeInTheDocument();
    await expect.element(page.getByRole('button', { name: 'family_start_with_me' })).toBeInTheDocument();
  });

  it('adds someone by name alone as one change, then offers undo', async () => {
    sdkMock.changeFamilyTree.mockResolvedValue({ changeId: 'change-1', tree: three(FamilyTreeRole.Editor) } as never);
    await show(familyTree({ people: [] }));
    await page.getByTestId('family-empty').getByRole('button', { name: 'family_someone_without_photos' }).click();
    await page.getByTestId('family-popover').getByRole('textbox').fill('Johan');
    await userEvent.keyboard('{Enter}');

    await expect.poll(() => sdkMock.changeFamilyTree.mock.calls.length).toBe(1);
    const { operations } = sdkMock.changeFamilyTree.mock.calls[0][0].familyTreeChangesDto;
    expect(operations).toHaveLength(1);
    expect(operations[0]).toMatchObject({ type: FamilyOperationType.PersonAdd, name: 'Johan' });

    sdkMock.undoFamilyTreeChange.mockResolvedValue({ changeId: 'change-2', tree: familyTree({ people: [] }) } as never);
    await page.getByRole('button', { name: 'undo' }).first().click();
    await expect.poll(() => sdkMock.undoFamilyTreeChange.mock.calls.length).toBe(1);
    expect(sdkMock.undoFamilyTreeChange.mock.calls[0][0]).toMatchObject({ changeId: 'change-1' });
  });

  it('asks before removing someone who joins two parts of the tree, and keeps their place when told to', async () => {
    const tree = familyTree({ people: ['anna', 'bram', 'cleo'], parents: { bram: ['anna'], cleo: ['bram'] } });
    sdkMock.changeFamilyTree.mockResolvedValue({ changeId: 'c', tree } as never);
    await show(tree);
    await open('Bram');
    await page.getByRole('button', { name: 'family_remove_person' }).click();
    expect(sdkMock.changeFamilyTree).not.toHaveBeenCalled();
    await page.getByRole('button', { name: 'family_keep_place' }).click();

    await expect.poll(() => sdkMock.changeFamilyTree.mock.calls.length).toBe(1);
    expect(sdkMock.changeFamilyTree.mock.calls[0][0].familyTreeChangesDto.operations).toEqual([
      { type: FamilyOperationType.PersonRemove, memberId: 'bram', version: 1, keepPlace: true },
    ]);
  });

  it.each([
    { choice: 'family_link', sent: { type: FamilyOperationType.Copy, link: true } },
    { choice: 'family_copy', sent: { type: FamilyOperationType.Copy, link: false } },
    { choice: 'family_add_separately', sent: { type: FamilyOperationType.PersonAdd, name: 'Dora' } },
  ])('dragging in someone who is in another tree asks first: $choice', async ({ choice, sent }) => {
    sdkMock.getFamilyTreePeople.mockResolvedValue([
      {
        name: 'Dora',
        birthDate: null,
        profile: { type: 'user-person', id: 'person-1' },
        matches: [{ treeId: 'tree-2', treeName: 'Holt', memberId: 'member-9', name: 'Dora Holt' }],
      },
    ] as never);
    sdkMock.changeFamilyTree.mockResolvedValue({ changeId: 'c', tree: three(FamilyTreeRole.Editor) } as never);
    await show(three(FamilyTreeRole.Editor));
    await expect.element(page.getByTestId('family-list-person')).toBeInTheDocument();
    dropOnAnna(page.getByTestId('family-list-person').element());

    await expect.element(page.getByText('family_copy_title')).toBeInTheDocument();
    expect(sdkMock.changeFamilyTree).not.toHaveBeenCalled();
    await page.getByTestId('family-popover').getByText(choice, { exact: true }).click();
    await expect.poll(() => sdkMock.changeFamilyTree.mock.calls.length).toBe(1);
    const { operations } = sdkMock.changeFamilyTree.mock.calls[0][0].familyTreeChangesDto;
    expect(operations[0]).toMatchObject(sent);
    if (choice !== 'family_add_separately') {
      expect(operations[0]).toMatchObject({ sourceTreeId: 'tree-2', sourceMemberId: 'member-9' });
    }
  });

  it('calls an unnamed person what they are called in the photos, and keeps it on request', async () => {
    const tree = familyTree({
      people: [['anna', { name: '', profileName: 'Anna Holt' }], 'bram'],
      couples: [['anna', 'bram']],
    });
    sdkMock.changeFamilyTree.mockResolvedValue({ changeId: 'c', tree } as never);
    await show(tree);
    await open('Anna Holt');
    const name = page.getByTestId('family-details').getByRole('textbox').first();
    // The tree itself still has no name, so nothing looks as if it were stored.
    expect((name.element() as HTMLInputElement).value).toBe('');
    await page.getByRole('button', { name: 'family_use_name' }).click();
    await expect.poll(() => sdkMock.changeFamilyTree.mock.calls.length).toBe(1);
    expect(sdkMock.changeFamilyTree.mock.calls[0][0].familyTreeChangesDto.operations).toEqual([
      expect.objectContaining({ type: FamilyOperationType.PersonUpdate, memberId: 'anna', name: 'Anna Holt' }),
    ]);
  });

  it('keeps nothing of a tree on the page once access to it ended', async () => {
    await show(three(FamilyTreeRole.Editor));
    sdkMock.getFamilyTree.mockRejectedValue(Object.assign(new Error('gone'), { status: 404 }));
    sdkMock.isHttpError.mockReturnValue(true);
    dispatchEvent(new Event('focus'));
    await expect.poll(() => vi.mocked(goto).mock.calls.length).toBe(1);
    await expect.element(page.getByTestId('family-tree-page')).not.toBeVisible();
  });

  it('keeps an undo that failed on the network, to try again', async () => {
    const tree = three(FamilyTreeRole.Editor);
    sdkMock.changeFamilyTree.mockResolvedValue({ changeId: 'change-1', tree } as never);
    await show(tree);
    await open('Cleo');
    await page.getByRole('button', { name: 'family_open_here' }).click();
    await expect.poll(() => sdkMock.changeFamilyTree.mock.calls.length).toBe(1);
    sdkMock.undoFamilyTreeChange.mockRejectedValueOnce(new Error('network'));
    sdkMock.undoFamilyTreeChange.mockResolvedValue({ changeId: null, tree } as never);
    // By keyboard: a toast of an earlier test may still offer an undo button of its own. Pressed until it is taken,
    // since nothing is undone while a change is being saved.
    const undoUntil = (calls: number) =>
      expect
        .poll(async () => {
          if (sdkMock.undoFamilyTreeChange.mock.calls.length < calls) {
            await userEvent.keyboard('{Control>}z{/Control}');
          }
          return sdkMock.undoFamilyTreeChange.mock.calls.length;
        })
        .toBe(calls);
    await undoUntil(1);
    await undoUntil(2);
    expect(sdkMock.undoFamilyTreeChange.mock.calls[1][0]).toMatchObject({ changeId: 'change-1' });
  });

  it('opens the years of a partnership from the details, without the line on the board', async () => {
    await show(three(FamilyTreeRole.Editor));
    await open('Anna');
    await page.getByRole('button', { name: 'family_edit_partnership' }).click();
    await expect.element(page.getByTestId('family-popover').getByRole('combobox')).toBeInTheDocument();
  });
});
