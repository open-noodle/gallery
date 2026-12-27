import { BadRequestException, ForbiddenException } from '@nestjs/common';
import type { Writable } from 'node:stream';
import type { AuthUser, TransactionHandle } from 'src/database.js';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import { AssetVisibility, Permission } from 'src/enum.js';
import type { LibraryLoginRepository } from 'src/gallery/repositories/library-login.repository.js';

/** On AuthDto, when the account that signed in works in another account's library. */
export type LibraryLoginAuth = {
  login: AuthUser;
  owner: Pick<AuthUser, 'id' | 'quotaSizeInBytes' | 'quotaUsageInBytes'>;
};

/**
What a login does with a route of this permission when it works in another account's library:
- `library`: acts as the owner of the library, on its photos, people, albums and sharing;
- `login`: stays itself, on its own account. Also every admin route, and every route that names no permission;
- `owner`: refused, only the owner of the library may.
*/
type LoginScope = 'library' | 'login' | 'owner';

/**
Exhaustive on purpose: a new permission does not compile until it is classified. When in doubt choose `login`, which can
never reach the owner's account.
*/
export const LOGIN_SCOPES: Record<Permission, LoginScope> = {
  [Permission.All]: 'login',

  [Permission.ActivityCreate]: 'library',
  [Permission.ActivityRead]: 'library',
  [Permission.ActivityUpdate]: 'library',
  [Permission.ActivityDelete]: 'library',
  [Permission.ActivityStatistics]: 'library',

  [Permission.ApiKeyCreate]: 'login',
  [Permission.ApiKeyRead]: 'login',
  [Permission.ApiKeyUpdate]: 'login',
  [Permission.ApiKeyDelete]: 'login',
  [Permission.ApiKeyRotate]: 'login',

  [Permission.AssetRead]: 'library',
  [Permission.AssetUpdate]: 'library',
  [Permission.AssetDelete]: 'library',
  [Permission.AssetStatistics]: 'library',
  [Permission.AssetShare]: 'library',
  [Permission.AssetView]: 'library',
  [Permission.AssetDownload]: 'library',
  [Permission.AssetUpload]: 'library',
  [Permission.AssetCopy]: 'library',
  [Permission.AssetDerive]: 'library',
  [Permission.AssetFileRead]: 'library',
  [Permission.AssetFileDelete]: 'library',
  [Permission.AssetFileDownload]: 'library',
  [Permission.AssetEditGet]: 'library',
  [Permission.AssetEditCreate]: 'library',
  [Permission.AssetEditDelete]: 'library',

  [Permission.AlbumCreate]: 'library',
  [Permission.AlbumRead]: 'library',
  [Permission.AlbumUpdate]: 'library',
  [Permission.AlbumDelete]: 'library',
  [Permission.AlbumStatistics]: 'library',
  [Permission.AlbumShare]: 'library',
  [Permission.AlbumDownload]: 'library',
  [Permission.AlbumAssetCreate]: 'library',
  [Permission.AlbumAssetDelete]: 'library',
  [Permission.AlbumUserCreate]: 'library',
  [Permission.AlbumUserUpdate]: 'library',
  [Permission.AlbumUserDelete]: 'library',

  [Permission.AuthChangePassword]: 'login',
  [Permission.AuthDeviceDelete]: 'login',
  [Permission.ArchiveRead]: 'library',

  [Permission.BackupList]: 'login',
  [Permission.BackupDownload]: 'login',
  [Permission.BackupUpload]: 'login',
  [Permission.BackupDelete]: 'login',

  // Joins the owner's people with another account's, for good: the owner's decision.
  [Permission.ClusterGroupRead]: 'login',
  [Permission.ClusterGroupLeave]: 'owner',
  [Permission.ClusterGroupAdmin]: 'owner',
  [Permission.ClusterGroupRequestCreate]: 'owner',
  [Permission.ClusterGroupRequestRead]: 'login',
  [Permission.ClusterGroupRequestDelete]: 'owner',

  [Permission.AdminConfigRead]: 'login',
  [Permission.AdminConfigUpdate]: 'login',
  [Permission.UserConfigRead]: 'login',

  [Permission.DuplicateRead]: 'library',
  [Permission.DuplicateDelete]: 'library',
  [Permission.CleanupRead]: 'library',
  [Permission.CleanupUpdate]: 'library',

  [Permission.FaceCreate]: 'library',
  [Permission.FaceRead]: 'library',
  [Permission.FaceUpdate]: 'library',
  [Permission.FaceDelete]: 'library',
  [Permission.FolderRead]: 'library',

  // The routes that manage jobs are admin routes; the others rebuild a photo's own thumbnails or depth map.
  [Permission.JobCreate]: 'library',
  [Permission.JobRead]: 'login',

  // External libraries, all admin routes.
  [Permission.LibraryCreate]: 'login',
  [Permission.LibraryRead]: 'login',
  [Permission.LibraryUpdate]: 'login',
  [Permission.LibraryDelete]: 'login',
  [Permission.LibraryStatistics]: 'login',

  [Permission.TimelineRead]: 'library',
  [Permission.TimelineDownload]: 'library',
  [Permission.Maintenance]: 'login',
  [Permission.MapRead]: 'library',
  [Permission.MapSearch]: 'library',

  [Permission.MemoryCreate]: 'library',
  [Permission.MemoryRead]: 'library',
  [Permission.MemoryUpdate]: 'library',
  [Permission.MemoryDelete]: 'library',
  [Permission.MemoryStatistics]: 'library',
  [Permission.MemoryAssetCreate]: 'library',
  [Permission.MemoryAssetDelete]: 'library',

  [Permission.NotificationCreate]: 'login',
  [Permission.NotificationRead]: 'login',
  [Permission.NotificationUpdate]: 'login',
  [Permission.NotificationDelete]: 'login',

  // Partner sharing hands the whole library to another account.
  [Permission.PartnerCreate]: 'owner',
  [Permission.PartnerRead]: 'library',
  [Permission.PartnerUpdate]: 'owner',
  [Permission.PartnerDelete]: 'owner',

  [Permission.PasskeyRead]: 'login',
  [Permission.PasskeyUpdate]: 'login',
  [Permission.PasskeyDelete]: 'login',

  [Permission.PersonCreate]: 'library',
  [Permission.PersonRead]: 'library',
  [Permission.PersonUpdate]: 'library',
  [Permission.PersonDelete]: 'library',
  [Permission.PersonStatistics]: 'library',
  [Permission.PersonMerge]: 'library',
  [Permission.PersonReassign]: 'library',

  [Permission.PinCodeCreate]: 'login',
  [Permission.PinCodeUpdate]: 'login',
  [Permission.PinCodeDelete]: 'login',

  [Permission.PluginCreate]: 'login',
  [Permission.PluginRead]: 'login',
  [Permission.PluginUpdate]: 'login',
  [Permission.PluginDelete]: 'login',

  [Permission.ServerAbout]: 'login',
  [Permission.ServerApkLinks]: 'login',
  [Permission.ServerStorage]: 'login',
  [Permission.ServerStatistics]: 'login',
  [Permission.ServerVersionCheck]: 'login',
  [Permission.ServerLicenseRead]: 'login',
  [Permission.ServerLicenseUpdate]: 'login',
  [Permission.ServerLicenseDelete]: 'login',

  [Permission.SessionCreate]: 'login',
  [Permission.SessionRead]: 'login',
  [Permission.SessionUpdate]: 'login',
  [Permission.SessionDelete]: 'login',
  [Permission.SessionLock]: 'login',

  [Permission.SharedLinkCreate]: 'library',
  [Permission.SharedLinkRead]: 'library',
  [Permission.SharedLinkUpdate]: 'library',
  [Permission.SharedLinkDelete]: 'library',

  [Permission.StackCreate]: 'library',
  [Permission.StackRead]: 'library',
  [Permission.StackUpdate]: 'library',
  [Permission.StackDelete]: 'library',

  // The checkpoints belong to the session, which is the login's own; the rows are the library's.
  [Permission.SyncStream]: 'library',
  [Permission.SyncCheckpointRead]: 'library',
  [Permission.SyncCheckpointUpdate]: 'library',
  [Permission.SyncCheckpointDelete]: 'library',

  [Permission.SystemConfigRead]: 'login',
  [Permission.SystemConfigUpdate]: 'login',
  [Permission.SystemMetadataRead]: 'login',
  [Permission.SystemMetadataUpdate]: 'login',

  [Permission.TagCreate]: 'library',
  [Permission.TagRead]: 'library',
  [Permission.TagUpdate]: 'library',
  [Permission.TagDelete]: 'library',
  [Permission.TagAsset]: 'library',

  [Permission.UserRead]: 'login',
  [Permission.UserUpdate]: 'login',
  [Permission.UserLicenseCreate]: 'login',
  [Permission.UserLicenseRead]: 'login',
  [Permission.UserLicenseUpdate]: 'login',
  [Permission.UserLicenseDelete]: 'login',
  [Permission.UserOnboardingRead]: 'login',
  [Permission.UserOnboardingUpdate]: 'login',
  [Permission.UserOnboardingDelete]: 'login',
  [Permission.UserPreferenceRead]: 'login',
  [Permission.UserPreferenceUpdate]: 'login',
  [Permission.UserProfileImageCreate]: 'login',
  [Permission.UserProfileImageRead]: 'login',
  [Permission.UserProfileImageUpdate]: 'login',
  [Permission.UserProfileImageDelete]: 'login',

  [Permission.QueueRead]: 'login',
  [Permission.QueueUpdate]: 'login',
  [Permission.QueueJobCreate]: 'login',
  [Permission.QueueJobRead]: 'login',
  [Permission.QueueJobUpdate]: 'login',
  [Permission.QueueJobDelete]: 'login',

  // A workflow runs unattended on every later upload to the library.
  [Permission.WorkflowCreate]: 'owner',
  [Permission.WorkflowRead]: 'login',
  [Permission.WorkflowUpdate]: 'owner',
  [Permission.WorkflowDelete]: 'owner',
  [Permission.WorkflowLogs]: 'login',

  [Permission.AdminUserCreate]: 'login',
  [Permission.AdminUserRead]: 'login',
  [Permission.AdminUserUpdate]: 'login',
  [Permission.AdminUserDelete]: 'login',
  [Permission.AdminSessionRead]: 'login',
  [Permission.AdminAuthUnlinkAll]: 'login',

  [Permission.SharedSpaceCreate]: 'library',
  [Permission.SharedSpaceRead]: 'library',
  [Permission.SharedSpaceUpdate]: 'library',
  [Permission.SharedSpaceDelete]: 'library',
  [Permission.SharedSpaceMemberCreate]: 'library',
  [Permission.SharedSpaceMemberUpdate]: 'library',
  [Permission.SharedSpaceMemberDelete]: 'library',
  [Permission.SharedSpaceAssetCreate]: 'library',
  [Permission.SharedSpaceAssetRead]: 'library',
  [Permission.SharedSpaceAssetDelete]: 'library',
  [Permission.SharedSpaceLibraryCreate]: 'library',
  [Permission.SharedSpaceLibraryDelete]: 'library',
  [Permission.SharedSpaceAlbumCreate]: 'library',
  [Permission.SharedSpaceAlbumUpdate]: 'library',
  [Permission.SharedSpaceAlbumDelete]: 'library',
  [Permission.SharedSpaceAlbumFolderCreate]: 'library',
  [Permission.SharedSpaceAlbumFolderUpdate]: 'library',
  [Permission.SharedSpaceAlbumFolderDelete]: 'library',
  [Permission.UserGroupCreate]: 'library',
  [Permission.UserGroupRead]: 'library',
  [Permission.UserGroupUpdate]: 'library',
  [Permission.UserGroupDelete]: 'library',
};

/**
The last step of `AuthService.authenticate`, after its own checks have passed on the account that signed in. Where that
account works in another account's library, `auth.user` becomes the owner on the library's routes and stays the login on
every other. Only the id and the storage quota are the owner's: `isAdmin`, name and email are always the login's, so no
route can see administrator rights the login does not have itself. The session is never elevated: the locked folder and
its PIN code are the owner's alone.
*/
export async function enterLibrary(
  repository: Pick<LibraryLoginRepository, 'getOwner'>,
  auth: AuthDto,
  { adminRoute, permission }: { adminRoute: boolean; permission?: Permission | false },
): Promise<AuthDto> {
  if (auth.sharedLink) {
    return auth;
  }

  const owner = await repository.getOwner(auth.user.id);
  if (!owner) {
    return auth;
  }

  const entered: AuthDto = {
    ...auth,
    libraryLogin: { login: auth.user, owner },
    ...(auth.session && { session: { ...auth.session, hasElevatedPermission: false } }),
  };
  const scope = adminRoute || !permission ? 'login' : LOGIN_SCOPES[permission];
  if (scope === 'owner') {
    throw new ForbiddenException('Only the owner of this library can do this');
  }
  return scope === 'library' ? { ...entered, user: { ...auth.user, ...owner } } : entered;
}

/** The account that signed in, whichever library it works in. */
export const loginId = (auth: AuthDto) => auth.libraryLogin?.login.id ?? auth.user.id;

/** The account whose library the login works in, on any route. */
export const libraryOwnerId = (auth: AuthDto) => auth.libraryLogin?.owner.id ?? auth.user.id;

type OwnAccount = {
  id: string;
  profileImagePath: string | null;
  quotaSizeInBytes: number | null;
  quotaUsageInBytes: number;
};

/**
The account as it is told to its own clients. Every client compares `asset.ownerId` with this id to decide what is its
own (the apps back up, trash and free up space only then), so a login reads the library's id with its own name, email and
rights. The profile image route is by id and would answer with the owner's picture, so a login shows its initials.
*/
export const asOwnAccount = <T extends OwnAccount>(user: T, owner: LibraryLoginAuth['owner'] | undefined): T =>
  owner ? { ...user, ...owner, profileImagePath: '' } : user;

export function refuseLibraryLogin(auth: AuthDto): void {
  if (auth.libraryLogin) {
    throw new ForbiddenException('The locked folder belongs to the owner of this library');
  }
}

/** A login cannot lock a photo: it would never see it again. */
export function refuseLocking(auth: AuthDto, visibility?: AssetVisibility | null): void {
  if (visibility === AssetVisibility.Locked) {
    refuseLibraryLogin(auth);
  }
}

/**
Who to record for an upload: the login that sends it, or `requested`, another account that works in the same library.
Nobody for a shared link, whose visitor has no account.
*/
export async function resolveAddedBy(
  repository: Pick<LibraryLoginRepository, 'getPeople'>,
  auth: AuthDto,
  requested?: string,
): Promise<string | undefined> {
  if (auth.sharedLink) {
    return;
  }
  const id = loginId(auth);
  if (!requested || requested === id) {
    return id;
  }
  const people = await repository.getPeople(libraryOwnerId(auth));
  if (people.every((person) => person.id !== requested)) {
    throw new BadRequestException('addedById must be an account that works in this library');
  }
  return requested;
}

/**
Nobody can share with a login: it only ever reads the library it works in, so what is shared with the account itself is
out of its reach. Sharing with the owner of that library reaches everyone in it. `members` already have access; what
was shared before the account became a login stays as it is.
*/
export async function refuseSharingWithLogins(
  repository: Pick<LibraryLoginRepository, 'getLogins'>,
  userIds: string[],
  members: string[] = [],
): Promise<void> {
  const added = userIds.filter((id) => !members.includes(id));
  const logins = new Set(await repository.getLogins(added));
  if (logins.size > 0) {
    // The web shows 75 characters of a server message.
    throw new BadRequestException('This account works in another library: share with its owner instead');
  }
}

/** The accounts to offer in a list of people to share with, for every client (`refuseSharingWithLogins`). */
export async function withoutLogins<T extends { id: string }>(
  repository: Pick<LibraryLoginRepository, 'getLogins'>,
  users: T[],
): Promise<T[]> {
  const logins = new Set(await repository.getLogins(users.map(({ id }) => id)));
  return users.filter(({ id }) => !logins.has(id));
}

type LoginStream = LibraryLoginAuth & { locked: Set<string> };
const loginStreams = new WeakMap<Writable, LoginStream>();

/**
Marks a sync response as a login's. The rows are read as the owner, except the account's own (`loginId`), and
`tailorSyncItem` fits them to the login on their way out. Upstream syncs locked photos to their owner's apps, which hide
them behind the PIN code; a login's stream carries none of their content.
*/
export async function tailorSync(
  repository: Pick<LibraryLoginRepository, 'getLockedAssetIds'>,
  { libraryLogin }: AuthDto,
  response: Writable,
  trx: TransactionHandle,
): Promise<void> {
  if (!libraryLogin) {
    return;
  }

  const locked = await repository.getLockedAssetIds(libraryLogin.owner.id, trx);
  loginStreams.set(response, { ...libraryLogin, locked });
}

type SyncData = { id?: string; userId?: string; assetId?: string; visibility?: AssetVisibility };

/**
A sync row as this response may carry it, or undefined to leave it out.
- The account's own rows (user, preferences) carry the library's id, as `asOwnAccount` does.
- A locked asset keeps the row that says it is locked, because an app that had it must hide it, with nothing in it but
  ids, checksum and type. What hangs off it (EXIF, faces, text, edits, albums) is left out.
*/
export function tailorSyncItem<T extends { type: string; data: object }>(response: Writable, item: T): T | undefined {
  const stream = loginStreams.get(response);
  if (!stream) {
    return item;
  }

  const { login, owner, locked } = stream;
  const data = item.data as SyncData;
  if (item.type.startsWith('AuthUser')) {
    return { ...item, data: { ...data, ...owner, hasProfileImage: false } };
  }
  if (item.type.startsWith('UserMetadata')) {
    return { ...item, data: { ...data, userId: data.userId === login.id ? owner.id : data.userId } };
  }
  if (item.type.includes('Delete')) {
    return item;
  }
  if (data.assetId && locked.has(data.assetId)) {
    return;
  }
  if (!data.id || !locked.has(data.id) || data.visibility === undefined) {
    return item;
  }
  const blank = { thumbhash: null, duration: null, width: null, height: null, stackId: null };
  const dates = { fileCreatedAt: null, fileModifiedAt: null, createdAt: null, localDateTime: null };
  return { ...item, data: { ...data, originalFileName: '', ...blank, ...dates } };
}

/** The room of the sockets that work in `ownerId`'s library with a login of their own. */
export const libraryLoginRoom = (ownerId: string) => `library-login:${ownerId}`;

/** Events in the owner's room that are for the owner alone: notifications, and anything about a locked asset. */
export const isOwnerOnlyEvent = (event: string, data: unknown[]): boolean =>
  event === 'on_notification' ||
  data.some((item) => {
    const payload = item as { visibility?: string; asset?: { visibility?: string } } | undefined;
    return [payload?.visibility, payload?.asset?.visibility].includes(AssetVisibility.Locked);
  });
