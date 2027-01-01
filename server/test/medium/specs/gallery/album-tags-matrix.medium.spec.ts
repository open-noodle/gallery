/**
Tags on albums (specs/2026-12-30-album-tags-design.md): who may tag an album, that a tag stays its owner's, and what
keeps or removes the link.
*/
import { Kysely } from 'kysely';
import { AlbumUserRole, JobStatus, SharedSpaceRole } from 'src/enum.js';
import { AlbumTagRepository } from 'src/gallery/repositories/album-tag.repository.js';
import { GalleryTagService } from 'src/gallery/services/gallery-tag.service.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AlbumUserRepository } from 'src/repositories/album-user.repository.js';
import { AlbumRepository } from 'src/repositories/album.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { EventRepository } from 'src/repositories/event.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { ResourceRepository } from 'src/repositories/resource.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { TagRepository } from 'src/repositories/tag.repository.js';
import { DB } from 'src/schema/index.js';
import { TagService } from 'src/services/tag.service.js';
import { upsertTags } from 'src/utils/tag.js';
import { MediumTestContext, newMediumService } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

let defaultDatabase: Kysely<DB>;

beforeAll(async () => {
  defaultDatabase = await getKyselyDB();
});

const setup = () => {
  const { sut, ctx } = newMediumService(GalleryTagService, {
    database: defaultDatabase,
    real: [
      AccessRepository,
      AlbumRepository,
      AlbumTagRepository,
      AlbumUserRepository,
      AssetRepository,
      SharedSpaceRepository,
      TagRepository,
    ],
    mock: [EventRepository, JobRepository, LoggingRepository, ResourceRepository],
  });
  return { sut, ctx, tags: ctx.getService(TagService) };
};

const newTag = async (ctx: MediumTestContext, userId: string, value: string) => {
  const [tag] = await upsertTags(ctx.get(TagRepository), { userId, tags: [value] });
  return tag;
};

const linksOf = (ctx: MediumTestContext, albumId: string) =>
  ctx.database.selectFrom('album_tag').selectAll().where('albumId', '=', albumId).execute();

type Actor =
  | 'album owner'
  | 'album editor'
  | 'album viewer'
  | 'space owner'
  | 'space editor'
  | 'space viewer'
  | 'stranger'
  | 'server admin';

// Whoever can open the album can put their own tags on it, the server admin included only when they can open it.
const mayTag: Record<Actor, boolean> = {
  'album owner': true,
  'album editor': true,
  'album viewer': true,
  'space owner': true,
  'space editor': true,
  'space viewer': true,
  stranger: false,
  'server admin': false,
};

const albumRoles: Partial<Record<Actor, AlbumUserRole>> = {
  'album editor': AlbumUserRole.Editor,
  'album viewer': AlbumUserRole.Viewer,
};
const spaceRoles: Partial<Record<Actor, SharedSpaceRole>> = {
  'space owner': SharedSpaceRole.Owner,
  'space editor': SharedSpaceRole.Editor,
  'space viewer': SharedSpaceRole.Viewer,
};

const newWorld = async (ctx: MediumTestContext, actor: Actor) => {
  const { user: owner } = await ctx.newUser();
  const { user: other } = await ctx.newUser({ isAdmin: actor === 'server admin' });
  const { album } = await ctx.newAlbum({ ownerId: owner.id });
  const albumRole = albumRoles[actor];
  if (albumRole) {
    await ctx.newAlbumUser({ albumId: album.id, userId: other.id, role: albumRole });
  }
  const spaceRole = spaceRoles[actor];
  if (spaceRole) {
    const { space } = await ctx.newSharedSpace({ createdById: owner.id });
    await ctx.newSharedSpaceMember({ spaceId: space.id, userId: other.id, role: spaceRole });
    await ctx.newSharedSpaceAlbum({ spaceId: space.id, albumId: album.id, addedById: owner.id });
  }
  const user = actor === 'album owner' ? owner : other;
  const bystander = actor === 'album owner' ? other : owner;
  return {
    album,
    auth: factory.auth({ user: { id: user.id, isAdmin: actor === 'server admin' } }),
    bystander: factory.auth({ user: { id: bystander.id } }),
  };
};

describe(GalleryTagService.name, () => {
  describe.each(Object.entries(mayTag) as [Actor, boolean][])('%s', (actor, allowed) => {
    it(`${allowed ? 'can' : 'cannot'} put their own tag on the album, and nobody else sees it`, async () => {
      const { sut, ctx } = setup();
      const { album, auth, bystander } = await newWorld(ctx, actor);
      const tag = await newTag(ctx, auth.user.id, 'Trips/Ski');
      const links = [{ tagId: tag.id, albumIds: [album.id] }];

      await expect(sut.tagAlbums(auth, { tagIds: [tag.id], albumIds: [album.id] })).resolves.toEqual({
        count: allowed ? 1 : 0,
      });
      await expect(linksOf(ctx, album.id)).resolves.toHaveLength(allowed ? 1 : 0);
      await expect(sut.getAlbums(auth)).resolves.toEqual(allowed ? links : []);
      await expect(sut.getAlbums(bystander)).resolves.toEqual([]);
    });

    it("cannot add or remove another user's tag", async () => {
      const { sut, ctx } = setup();
      const { album, auth, bystander } = await newWorld(ctx, actor);
      const theirs = await newTag(ctx, bystander.user.id, 'theirs');
      const dto = { tagIds: [theirs.id], albumIds: [album.id] };

      await expect(sut.tagAlbums(auth, dto)).resolves.toEqual({ count: 0 });
      await expect(linksOf(ctx, album.id)).resolves.toEqual([]);

      await ctx.get(AlbumTagRepository).upsert([{ tagId: theirs.id, albumId: album.id }]);
      await expect(sut.untagAlbums(auth, dto)).resolves.toEqual({ count: 0 });
      await expect(linksOf(ctx, album.id)).resolves.toHaveLength(1);
    });
  });

  it('counts albums, and an album that already has the tag is not counted again', async () => {
    const { sut, ctx } = setup();
    const { user } = await ctx.newUser();
    const auth = factory.auth({ user });
    const { album: first } = await ctx.newAlbum({ ownerId: user.id });
    const { album: second } = await ctx.newAlbum({ ownerId: user.id });
    const ski = await newTag(ctx, user.id, 'ski');
    const tahoe = await newTag(ctx, user.id, 'tahoe');

    await expect(sut.tagAlbums(auth, { tagIds: [ski.id], albumIds: [first.id] })).resolves.toEqual({ count: 1 });
    const both = { tagIds: [ski.id, tahoe.id], albumIds: [first.id, second.id] };
    await expect(sut.tagAlbums(auth, both)).resolves.toEqual({ count: 2 });
    await expect(sut.tagAlbums(auth, both)).resolves.toEqual({ count: 0 });
    await expect(sut.untagAlbums(auth, both)).resolves.toEqual({ count: 2 });
    await expect(sut.getAlbums(auth)).resolves.toEqual([]);
  });

  it('does not tag the photos in the album', async () => {
    const { sut, ctx } = setup();
    const { album, asset, owner } = await ctx.newSharedAlbum();
    const tag = await newTag(ctx, owner.id, 'ski');

    await sut.tagAlbums(factory.auth({ user: owner }), { tagIds: [tag.id], albumIds: [album.id] });

    await expect(
      ctx.database.selectFrom('tag_asset').selectAll().where('assetId', '=', asset.id).execute(),
    ).resolves.toEqual([]);
  });

  it('takes the tag off an album that is no longer shared with the user', async () => {
    const { sut, ctx } = setup();
    const { album, sharedWith } = await ctx.newSharedAlbum();
    const auth = factory.auth({ user: sharedWith });
    const tag = await newTag(ctx, sharedWith.id, 'ski');
    await sut.tagAlbums(auth, { tagIds: [tag.id], albumIds: [album.id] });
    await ctx.get(AlbumUserRepository).delete({ albumId: album.id, userId: sharedWith.id });

    await expect(sut.untagAlbums(auth, { tagIds: [tag.id], albumIds: [album.id] })).resolves.toEqual({ count: 1 });
  });

  it('keeps the link when the tag is renamed, and drops it with the tag or the album', async () => {
    const { sut, ctx, tags } = setup();
    const { user } = await ctx.newUser();
    const auth = factory.auth({ user });
    const { album: kept } = await ctx.newAlbum({ ownerId: user.id });
    const { album: deleted } = await ctx.newAlbum({ ownerId: user.id });
    const tag = await newTag(ctx, user.id, 'ski');
    await sut.tagAlbums(auth, { tagIds: [tag.id], albumIds: [kept.id, deleted.id] });

    await tags.update(auth, tag.id, { name: 'skiing' });
    await expect(linksOf(ctx, kept.id)).resolves.toHaveLength(1);

    await ctx.get(AlbumRepository).delete(deleted.id);
    await expect(sut.getAlbums(auth)).resolves.toEqual([{ tagId: tag.id, albumIds: [kept.id] }]);

    await tags.remove(auth, tag.id);
    await expect(linksOf(ctx, kept.id)).resolves.toEqual([]);
  });

  it('keeps a tag that is only on an album, and its parents, in the cleanup of empty tags', async () => {
    const { sut, ctx, tags } = setup();
    const { user } = await ctx.newUser();
    const auth = factory.auth({ user });
    const { album } = await ctx.newAlbum({ ownerId: user.id });
    const tag = await newTag(ctx, user.id, 'Trips/Ski');
    await newTag(ctx, user.id, 'Trips/Unused');
    await sut.tagAlbums(auth, { tagIds: [tag.id], albumIds: [album.id] });

    await expect(tags.handleTagCleanup()).resolves.toBe(JobStatus.Success);
    const left = await tags.getAll(auth);
    expect(left.map(({ value }) => value)).toEqual(['Trips', 'Trips/Ski']);

    await sut.untagAlbums(auth, { tagIds: [tag.id], albumIds: [album.id] });
    await tags.handleTagCleanup();
    await expect(tags.getAll(auth)).resolves.toEqual([]);
  });
});
