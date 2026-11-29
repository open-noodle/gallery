import {
  changeFamilyTree,
  createFamilyTree,
  FamilyOperationType,
  getFamilyTree,
  removeMember,
  SharedSpaceRole,
  type LoginResponseDto,
} from '@immich/sdk';
import { expect, test, type Page } from '@playwright/test';
import { randomUUID } from 'node:crypto';
import { createUserDto } from 'src/fixtures.js';
import { asBearerAuth, utils } from 'src/utils.js';

// Family trees, driven the way people use them: dragging faces onto a board that lays itself out. The rules, access and
// undo have their own suites on the server (test/medium/specs/gallery/family-tree-*); this one joins the pieces.

const member = (page: Page, name: string) => page.getByTestId('family-member').filter({ hasText: name });
const listed = (page: Page, name: string) => page.getByTestId('family-list-person').filter({ hasText: name });
const popover = (page: Page) => page.getByTestId('family-popover');

/** Where on the person the drop menu takes a release as that relation. */
const OFFSET = { partner: [0, 0], parent: [0, -84], child: [0, 84], sibling: [95, 0] } as const;

const centerOf = async (page: Page, name: string) => {
  const box = await member(page, name).boundingBox();
  return { x: box!.x + box!.width / 2, y: box!.y + 40 };
};
/** Waits until the board has finished moving, so a pointer position stays true. */
const settled = async (page: Page, name: string) => {
  let last = '';
  await expect
    .poll(async () => {
      const now = JSON.stringify(await member(page, name).boundingBox());
      const isSame = now === last;
      last = now;
      return isSame;
    })
    .toBe(true);
};
const drag = async (
  page: Page,
  from: ReturnType<Page['locator']>,
  target: string,
  relation: keyof typeof OFFSET,
  sentence?: string,
) => {
  await settled(page, target);
  const source = await from.boundingBox();
  const start = { x: source!.x + source!.width / 2, y: source!.y + Math.min(30, source!.height / 2) };
  const to = await centerOf(page, target);
  const [dx, dy] = OFFSET[relation];
  await page.mouse.move(start.x, start.y);
  await page.mouse.down();
  await page.mouse.move(start.x + 14, start.y + 4);
  await page.mouse.move(to.x, to.y, { steps: 8 });
  await page.mouse.move(to.x + dx, to.y + dy, { steps: 5 });
  if (sentence) {
    await expect(page.getByTestId('family-drop-sentence')).toHaveText(sentence);
  }
  await page.mouse.up();
};
/** Puts away the details and any question, so the whole board is free. */
const clear = async (page: Page) => {
  await page.keyboard.press('Escape');
  await page.keyboard.press('Escape');
  await expect(page.getByTestId('family-details')).toHaveCount(0);
  await page.getByRole('button', { name: 'Whole tree' }).click();
};

const sorted = (items: string[]) => items.toSorted((a, b) => a.localeCompare(b));

test.describe('Family trees', () => {
  let owner: LoginResponseDto;
  let editor: LoginResponseDto;
  let viewer: LoginResponseDto;
  let outsider: LoginResponseDto;
  let familyId: string;
  let friendsId: string;

  const graphOf = async (id: string) => {
    const tree = await getFamilyTree({ id }, { headers: asBearerAuth(owner.accessToken) });
    const name = new Map(tree.members.map((item) => [item.id, item.name]));
    return {
      people: sorted(tree.members.map((item) => item.name)),
      parents: sorted(tree.parents.map((edge) => `${name.get(edge.parentId)}>${name.get(edge.childId)}`)),
      partners: sorted(
        tree.partnerships.map((edge) =>
          sorted([name.get(edge.memberAId) ?? '', name.get(edge.memberBId) ?? '']).join('+'),
        ),
      ),
    };
  };
  const parentsOf = async (id: string) => {
    const { parents } = await graphOf(id);
    return parents;
  };

  test.beforeAll(async () => {
    utils.initSdk();
    await utils.resetDatabase();
    const admin = await utils.adminSetup();
    [owner, editor, viewer, outsider] = await Promise.all(
      ['owner', 'editor', 'viewer', 'outsider'].map((name) =>
        utils.userSetup(admin.accessToken, createUserDto.create(`family-${name}`)),
      ),
    );
    for (const name of ['Alex Marais', 'Theo Marais', 'Juno Marais', 'Lena Vos']) {
      const person = await utils.createPerson(owner.accessToken, { name });
      const asset = await utils.createAsset(owner.accessToken);
      await utils.createFace({ assetId: asset.id, personGroupId: person.id, sourceType: 'manual' });
    }
    const family = await utils.createSpace(owner.accessToken, { name: 'Family space' });
    const friends = await utils.createSpace(owner.accessToken, { name: 'Friends space' });
    familyId = family.id;
    friendsId = friends.id;
    for (const spaceId of [familyId, friendsId]) {
      await utils.addSpaceMember(owner.accessToken, spaceId, { userId: editor.userId, role: SharedSpaceRole.Editor });
      await utils.addSpaceMember(owner.accessToken, spaceId, { userId: viewer.userId, role: SharedSpaceRole.Viewer });
    }
  });

  test('builds three generations from empty by dragging, refuses a loop, repairs and undoes', async ({
    context,
    page,
  }) => {
    test.slow();
    await utils.setAuthCookies(context, owner.accessToken);
    await page.goto('/family');
    await page.getByTestId('family-trees-empty').getByRole('button', { name: 'New tree' }).click();
    await page.getByRole('dialog').getByLabel('Name').fill('Marais');
    await page.getByRole('dialog').getByRole('button', { name: 'Create' }).click();
    await expect(page.getByTestId('family-empty')).toBeVisible();
    const id = new URL(page.url()).pathname.split('/').at(-1)!;

    // The first person, dropped on the empty board.
    // The closing dialog swallows the pointer for a moment, so press until the page takes it.
    const board = await page.getByTestId('family-board').boundingBox();
    const alex = await listed(page, 'Alex').boundingBox();
    await expect(async () => {
      await page.mouse.up();
      await page.mouse.move(alex!.x + 30, alex!.y + 30);
      await page.mouse.down();
      await page.mouse.move(alex!.x + 60, alex!.y + 40);
      await page.mouse.move(board!.x + board!.width / 2, board!.y + board!.height / 2, { steps: 8 });
      await expect(page.getByText('Drop to start here')).toBeVisible({ timeout: 500 });
    }).toPass();
    await page.mouse.up();
    await expect(member(page, 'Alex')).toBeVisible();
    await clear(page);

    await drag(page, listed(page, 'Theo'), 'Alex', 'parent', 'Make Theo a parent of Alex');
    await expect(member(page, 'Theo')).toBeVisible();
    await clear(page);
    await drag(page, listed(page, 'Juno'), 'Alex', 'sibling', 'Make Juno a sibling of Alex');
    await expect(member(page, 'Juno')).toBeVisible();
    await clear(page);

    // A partner is not silently made a parent of the children.
    await drag(page, listed(page, 'Lena'), 'Theo', 'partner', 'Make Lena and Theo partners');
    await expect(popover(page)).toContainText('Is Lena also a parent of');
    expect(await parentsOf(id)).toEqual(['Theo Marais>Alex Marais', 'Theo Marais>Juno Marais']);
    await popover(page).getByRole('button', { name: 'No' }).click();
    await clear(page);

    // The generation before photographs: by name alone.
    await drag(page, page.getByTestId('family-list-unnamed'), 'Theo', 'parent');
    await popover(page).getByRole('textbox').fill('Johan Marais');
    await page.keyboard.press('Enter');
    await expect(member(page, 'Johan')).toBeVisible();
    await clear(page);
    const built = await graphOf(id);
    expect(built).toEqual({
      people: ['Alex Marais', 'Johan Marais', 'Juno Marais', 'Lena Vos', 'Theo Marais'],
      parents: ['Johan Marais>Theo Marais', 'Theo Marais>Alex Marais', 'Theo Marais>Juno Marais'],
      partners: ['Lena Vos+Theo Marais'],
    });

    // Nobody can be their own ancestor.
    await drag(page, member(page, 'Theo'), 'Alex', 'child', 'Alex descends from Theo');
    expect(await graphOf(id)).toEqual(built);

    // Repair a wrong link: let go of it in the details, then undo.
    await member(page, 'Juno').click();
    await page.getByTestId('family-details').getByRole('button', { name: 'Remove link to Theo Marais' }).click();
    await expect.poll(() => parentsOf(id)).not.toContain('Theo Marais>Juno Marais');
    await page.getByRole('button', { name: 'Undo' }).first().click();
    await expect.poll(() => graphOf(id)).toEqual(built);

    // Drawn again after a reload, from the server alone.
    await page.reload();
    await expect(page.getByTestId('family-member')).toHaveCount(5);
  });

  test('shows each space only its own trees, read-only to a viewer and to nobody outside', async ({ browser }) => {
    const headers = asBearerAuth(owner.accessToken);
    const one = await createFamilyTree({ familyTreeCreateDto: { name: 'Holt', spaceId: familyId } }, { headers });
    await createFamilyTree({ familyTreeCreateDto: { name: 'Brandt', spaceId: friendsId } }, { headers });

    const as = async (user: LoginResponseDto) => {
      const context = await browser.newContext();
      await utils.setAuthCookies(context, user.accessToken);
      return { context, page: await context.newPage() };
    };

    const editing = await as(editor);
    await editing.page.goto(`/spaces/${familyId}`);
    await editing.page.getByTestId('space-tab-family').click();
    await expect(editing.page.getByTestId('family-tree-card')).toHaveCount(1);
    await expect(editing.page.getByTestId('family-tree-card')).toContainText('Holt');
    await editing.page.getByTestId('family-tree-card').click();
    await editing.page.getByTestId('family-empty').getByRole('button', { name: 'Someone without photos' }).click();
    await popover(editing.page).getByRole('textbox').fill('Sarie Holt');
    await editing.page.keyboard.press('Enter');
    await expect(member(editing.page, 'Sarie')).toBeVisible();
    // An editor of the space may change the tree, and only its owner may share it further.
    await expect(editing.page.getByRole('button', { name: 'Share', exact: true })).toHaveCount(0);
    await editing.context.close();

    const viewing = await as(viewer);
    await viewing.page.goto(`/spaces/${friendsId}/family`);
    await expect(viewing.page.getByTestId('family-tree-card')).toHaveText(/Brandt/);
    await viewing.page.goto(`/spaces/${familyId}/family`);
    await viewing.page.getByTestId('family-tree-card').click();
    await member(viewing.page, 'Sarie').click();
    await expect(viewing.page.getByTestId('family-details')).toContainText('Sarie Holt');
    await expect(viewing.page.getByTestId('family-details').locator('input, textarea, select')).toHaveCount(0);
    await expect(viewing.page.getByTestId('family-people-list')).toHaveCount(0);
    await expect(viewing.page.getByRole('button', { name: 'Undo' })).toHaveCount(0);
    // Nothing to press, and a request made by hand is refused too.
    const tree = await getFamilyTree({ id: one.id }, { headers });
    const refused = await viewing.page.request.post(`/api/family-trees/${one.id}/changes`, {
      data: { operations: [{ type: 'person-remove', memberId: tree.members[0].id }] },
    });
    expect(refused.status()).toBe(403);
    const after = await getFamilyTree({ id: one.id }, { headers });
    expect(after.members).toHaveLength(1);

    // Removed from the space: the tree and its tab are gone, without an error page.
    await removeMember({ id: familyId, userId: viewer.userId }, { headers });
    await viewing.page.goto(`/family/${one.id}`);
    await expect(viewing.page).toHaveURL(/\/family$/);
    await expect(viewing.page.getByText('Holt')).toHaveCount(0);
    await viewing.page.goto(`/spaces/${familyId}/family`);
    await expect(viewing.page).toHaveURL(/\/spaces$/);
    await viewing.context.close();

    const outside = await as(outsider);
    await outside.page.goto(`/family/${one.id}`);
    await expect(outside.page).toHaveURL(/\/family$/);
    await expect(outside.page.getByTestId('family-trees-empty')).toBeVisible();
    await expect(outside.page.getByText('Holt')).toHaveCount(0);
    await outside.context.close();
  });

  test('copies someone without photos from another tree by name', async ({ context, page }) => {
    const headers = asBearerAuth(owner.accessToken);
    const created = await createFamilyTree({ familyTreeCreateDto: { name: 'Second branch' } }, { headers });
    await utils.setAuthCookies(context, owner.accessToken);
    await page.goto(`/family/${created.id}`);
    await page.getByRole('button', { name: 'Add person' }).click();
    await popover(page).getByRole('textbox').fill('Sarie');
    await popover(page).getByTestId('family-candidate').filter({ hasText: 'Sarie Holt' }).click();
    await popover(page).getByRole('button', { name: /^Copy/ }).click();
    await expect(member(page, 'Sarie')).toBeVisible();
    await expect.poll(() => graphOf(created.id)).toMatchObject({ people: ['Sarie Holt'] });
  });

  test('on a phone, press and hold drags a person, and a swipe pans instead', async ({ browser }) => {
    const headers = asBearerAuth(owner.accessToken);
    const created = await createFamilyTree({ familyTreeCreateDto: { name: 'Phone' } }, { headers });
    const [anna, bram] = [randomUUID(), randomUUID()];
    await changeFamilyTree(
      {
        id: created.id,
        familyTreeChangesDto: {
          operations: [
            { type: FamilyOperationType.PersonAdd, memberId: anna, name: 'Anna' },
            { type: FamilyOperationType.PersonAdd, memberId: bram, name: 'Bram' },
          ],
        },
      },
      { headers },
    );
    const context = await browser.newContext({ viewport: { width: 420, height: 860 }, hasTouch: true, isMobile: true });
    await utils.setAuthCookies(context, owner.accessToken);
    const page = await context.newPage();
    await page.goto(`/family/${created.id}`);
    await page.getByRole('button', { name: 'Whole tree' }).click();
    await settled(page, 'Anna');
    const cdp = await context.newCDPSession(page);
    const touch = (type: 'touchStart' | 'touchMove' | 'touchEnd', point?: { x: number; y: number }) =>
      cdp.send('Input.dispatchTouchEvent', { type, touchPoints: point ? [point] : [] });
    const move = async (from: { x: number; y: number }, to: { x: number; y: number }) => {
      for (let step = 1; step <= 10; step++) {
        const at = { x: from.x + ((to.x - from.x) * step) / 10, y: from.y + ((to.y - from.y) * step) / 10 };
        await touch('touchMove', at);
      }
    };

    // Moving at once is a swipe: the board pans and nothing is related.
    const start = await centerOf(page, 'Bram');
    await touch('touchStart', start);
    await move(start, { x: start.x, y: start.y + 120 });
    await expect(page.getByTestId('family-drop-sentence')).toHaveCount(0);
    await touch('touchEnd');
    await settled(page, 'Bram');
    const panned = await centerOf(page, 'Bram');
    expect(panned.y).toBeGreaterThan(start.y + 60);
    expect(await parentsOf(created.id)).toEqual([]);

    // Held first, the same finger drags the person.
    const target = await centerOf(page, 'Anna');
    await touch('touchStart', panned);
    // The hold starts the drag; a finger is never quite still, and moving a pixel is not yet a swipe.
    let jitter = 0;
    await expect(async () => {
      jitter = 1 - jitter;
      await touch('touchMove', { x: panned.x + jitter, y: panned.y });
      await expect(page.getByTestId('family-drop-sentence')).toBeVisible({ timeout: 100 });
    }).toPass();
    await move(panned, target);
    await move(target, { x: target.x, y: target.y - 84 });
    await expect(page.getByTestId('family-drop-sentence')).toHaveText('Make Bram a parent of Anna');
    await touch('touchEnd');
    await expect.poll(() => parentsOf(created.id)).toEqual(['Bram>Anna']);
    await context.close();
  });
});
