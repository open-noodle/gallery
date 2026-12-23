import { notAdded, othersTagsById, tagPickerOptions, tagWithOwnTags } from '#lib/gallery/utils/tag-picker-resolve.ts';
import { authManager } from '#lib/managers/auth-manager.svelte.ts';
import { handleError } from '#lib/utils/handle-error.ts';
import { factory } from '#test/unit/factories.ts';
import { resetAuth } from '#test/unit/gallery-auth.ts';
import { upsertTags, type TagResponseDto } from '@immich/sdk';

vi.mock('@immich/sdk', async (original) => ({
  ...(await original<typeof import('@immich/sdk')>()),
  upsertTags: vi.fn(),
}));
vi.mock('#lib/utils/handle-error.ts', () => ({ handleError: vi.fn() }));

const tag = (id: string, value: string) => ({ id, value }) as TagResponseDto;
const byId = (...tags: TagResponseDto[]) => Object.fromEntries(tags.map((t) => [t.id, t]));

describe('tagPickerOptions', () => {
  it('lists each value once, keeping the first tag of that value', () => {
    expect(tagPickerOptions([tag('a', 'Holiday'), tag('b', 'Wedding'), tag('c', 'Wedding')])).toEqual([
      { id: 'a', label: 'Holiday', value: 'a' },
      { id: 'b', label: 'Wedding', value: 'b' },
    ]);
  });

  it('labels a hierarchy value with the full value and merges equal ones', () => {
    expect(tagPickerOptions([tag('a', 'Events/2026/Summer'), tag('b', 'Events/2026/Summer')])).toEqual([
      { id: 'a', label: 'Events/2026/Summer', value: 'a' },
    ]);
  });

  it('keeps one option per tag for values with an empty part or the empty value', () => {
    expect(
      tagPickerOptions([
        tag('a', 'A/'),
        tag('b', 'A/'),
        tag('c', 'A//B'),
        tag('d', 'A//B'),
        tag('e', ''),
        tag('f', ''),
      ]),
    ).toEqual([
      { id: 'a', label: 'A/', value: 'a' },
      { id: 'b', label: 'A/', value: 'b' },
      { id: 'c', label: 'A//B', value: 'c' },
      { id: 'd', label: 'A//B', value: 'd' },
      { id: 'e', label: '', value: 'e' },
      { id: 'f', label: '', value: 'f' },
    ]);
  });

  it("keeps the server's order", () => {
    expect(tagPickerOptions([tag('b', 'B'), tag('x', 'A/'), tag('a', 'A')]).map(({ id }) => id)).toEqual([
      'b',
      'x',
      'a',
    ]);
  });
});

describe('tagWithOwnTags', () => {
  let tagAssets: ReturnType<typeof vi.fn<(assetIds: string[], tagIds: string[]) => Promise<boolean>>>;

  beforeEach(() => {
    vi.mocked(upsertTags).mockReset();
    vi.mocked(handleError).mockReset();
    tagAssets = vi.fn<(assetIds: string[], tagIds: string[]) => Promise<boolean>>().mockResolvedValue(true);
  });

  it("tags with the caller's own tag when another user's tag is picked", async () => {
    vi.mocked(upsertTags).mockResolvedValue([tag('own-wedding', 'Wedding')]);

    await expect(
      tagWithOwnTags(tagAssets, ['asset-1'], ['foreign-wedding'], byId(tag('foreign-wedding', 'Wedding'))),
    ).resolves.toBe(true);
    expect(upsertTags).toHaveBeenCalledExactlyOnceWith({ tagUpsertDto: { tags: ['Wedding'] } });
    expect(tagAssets).toHaveBeenCalledExactlyOnceWith(['asset-1'], ['own-wedding']);
  });

  it('matches the answer by value, not by position', async () => {
    vi.mocked(upsertTags).mockResolvedValue([tag('own-b', 'B'), tag('own-a', 'A')]);

    await tagWithOwnTags(tagAssets, ['asset-1'], ['x-a', 'x-b'], byId(tag('x-a', 'A'), tag('x-b', 'B')));

    expect(upsertTags).toHaveBeenCalledWith({ tagUpsertDto: { tags: ['A', 'B'] } });
    expect(tagAssets).toHaveBeenCalledWith(['asset-1'], ['own-a', 'own-b']);
  });

  it("keeps the caller's own tag id, which the upsert returns unchanged", async () => {
    vi.mocked(upsertTags).mockResolvedValue([tag('own-1', 'Holiday')]);

    await tagWithOwnTags(tagAssets, ['asset-1'], ['own-1'], byId(tag('own-1', 'Holiday')));

    expect(tagAssets).toHaveBeenCalledWith(['asset-1'], ['own-1']);
  });

  it('sends a hierarchy value exactly and a duplicate value once', async () => {
    vi.mocked(upsertTags).mockResolvedValue([tag('own-c', 'a/b/c'), tag('own-x', 'x')]);

    await tagWithOwnTags(
      tagAssets,
      ['asset-1'],
      ['foreign-c', 'own-x', 'other-c'],
      byId(tag('foreign-c', 'a/b/c'), tag('own-x', 'x'), tag('other-c', 'a/b/c')),
    );

    expect(upsertTags).toHaveBeenCalledExactlyOnceWith({ tagUpsertDto: { tags: ['a/b/c', 'x'] } });
    expect(tagAssets).toHaveBeenCalledWith(['asset-1'], ['own-c', 'own-x']);
  });

  it('does not resolve values with an empty part or the empty value and sends their picked ids', async () => {
    vi.mocked(upsertTags).mockResolvedValue([tag('own-w', 'Wedding')]);

    await tagWithOwnTags(
      tagAssets,
      ['asset-1'],
      ['t1', 't2', 't3', 'w'],
      byId(tag('t1', 'A/'), tag('t2', 'A//B'), tag('t3', ''), tag('w', 'Wedding')),
    );

    expect(upsertTags).toHaveBeenCalledExactlyOnceWith({ tagUpsertDto: { tags: ['Wedding'] } });
    expect(tagAssets).toHaveBeenCalledWith(['asset-1'], ['own-w', 't1', 't2', 't3']);
  });

  it('calls no upsert when nothing is resolvable', async () => {
    await tagWithOwnTags(tagAssets, ['asset-1'], ['t1', 'unknown'], byId(tag('t1', 'A/')));

    expect(upsertTags).not.toHaveBeenCalled();
    expect(tagAssets).toHaveBeenCalledWith(['asset-1'], ['t1', 'unknown']);
  });

  it('keeps the picked id when the answer lacks the value', async () => {
    vi.mocked(upsertTags).mockResolvedValue([]);

    await tagWithOwnTags(tagAssets, ['asset-1'], ['foreign'], byId(tag('foreign', 'Wedding')));

    expect(tagAssets).toHaveBeenCalledWith(['asset-1'], ['foreign']);
  });

  it('shows the error and tags nothing when the upsert fails', async () => {
    const error = new Error('boom');
    vi.mocked(upsertTags).mockRejectedValue(error);

    await expect(tagWithOwnTags(tagAssets, ['asset-1'], ['t'], byId(tag('t', 'Wedding')))).resolves.toBe(false);
    expect(handleError).toHaveBeenCalledWith(error, expect.any(String));
    expect(tagAssets).not.toHaveBeenCalled();
  });

  it('returns what tagging returns', async () => {
    vi.mocked(upsertTags).mockResolvedValue([tag('own', 'Wedding')]);
    tagAssets.mockResolvedValue(false);

    await expect(tagWithOwnTags(tagAssets, ['asset-1'], ['t'], byId(tag('t', 'Wedding')))).resolves.toBe(false);
  });
});

describe('with several owners', () => {
  const owned = (id: string, value: string, ownerId?: string) => ({ id, value, ownerId }) as TagResponseDto;

  beforeEach(() => {
    authManager.setUser(factory.user({ id: 'me' }));
    authManager.setPreferences(factory.preferences());
  });
  afterEach(() => resetAuth());

  it("offers the caller's own tag of a value, at the place of the first tag of that value", () => {
    const tags = [owned('x', 'A', 'other'), owned('w1', 'Wedding', 'other'), owned('w2', 'Wedding', 'me')];

    expect(tagPickerOptions(tags)).toEqual([
      { id: 'x', label: 'A', value: 'x' },
      { id: 'w2', label: 'Wedding', value: 'w2' },
    ]);
  });

  it('keeps the first tag of a value when nobody or no known user owns one', () => {
    expect(tagPickerOptions([owned('a', 'A', 'other'), owned('b', 'A')]).map(({ id }) => id)).toEqual(['a']);
    resetAuth();
    expect(tagPickerOptions([owned('a', 'A', 'other'), owned('b', 'A', 'me')]).map(({ id }) => id)).toEqual(['a']);
  });

  it("lists only tags known to be another user's in othersTagsById", () => {
    const tags = [owned('mine', 'A', 'me'), owned('theirs', 'A', 'other'), owned('unknown', 'A')];

    expect(Object.keys(othersTagsById(tags))).toEqual(['theirs']);
    resetAuth();
    expect(othersTagsById(tags)).toEqual({});
  });
});

describe('notAdded', () => {
  it('drops the ids the same save adds and keeps the rest in order', () => {
    expect(notAdded(['a', 'b', 'c'], ['b', 'x'])).toEqual(['a', 'c']);
    expect(notAdded(['a'], [])).toEqual(['a']);
  });
});
