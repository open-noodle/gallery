// Private mode in websocket pushes (specs/2026-12-27-private-mode-design.md, "Where it applies", websocket row). A
// push that carries a photo (`on_asset_update`, `on_upload_success`, `AssetUploadReadyV2`, `AssetEditReadyV2`) goes to
// the user's room as before, unless the photo is private: then only to the owner's sessions unlocked right now, through
// the session rooms every socket joins (websocket.repository.ts handleConnection), never the user room. Phones write
// these payloads straight into their database, so a hidden row synced to them would be undone; they get the row
// through sync instead. A private photo of someone else is pushed to nobody.
import type { AccessRepository } from 'src/repositories/access.repository.js';
import type { ClientEventMap, WebsocketRepository } from 'src/repositories/websocket.repository.js';

type Dependencies = {
  access: Pick<AccessRepository, 'assetPrivate'>;
  websocket: Pick<WebsocketRepository, 'clientSend'>;
};

type Recipients = Awaited<ReturnType<AccessRepository['assetPrivate']['getPrivatePushRecipients']>>;

/** The rooms a push about `assetId` to `userId` may reach: the user room, the owner's unlocked sessions, or none. */
const roomsFor = ({ privateIds, ownedIds, sessionIds }: Recipients, userId: string, assetId: string) => {
  if (!privateIds.has(assetId)) {
    return userId;
  }
  // Never an empty room list: socket.io sends `to([])` to every socket.
  return ownedIds.has(assetId) && sessionIds.length > 0 ? sessionIds : undefined;
};

/** Pushes one payload per photo to `userId`, each through the rooms private mode allows for it. */
export const clientSendAssets = async <T extends keyof ClientEventMap>(
  deps: Dependencies,
  event: T,
  userId: string,
  items: Array<{ assetId: string; data: ClientEventMap[T] }>,
): Promise<void> => {
  if (items.length === 0) {
    return;
  }
  const recipients = await deps.access.assetPrivate.getPrivatePushRecipients(
    userId,
    new Set(items.map(({ assetId }) => assetId)),
  );
  for (const { assetId, data } of items) {
    const rooms = roomsFor(recipients, userId, assetId);
    if (rooms) {
      deps.websocket.clientSend(event, rooms, ...data);
    }
  }
};

/**
Several pushes about one photo to `userId` (an upload's `on_upload_success` and `AssetUploadReadyV2`): the rooms are
looked up once, and the returned function sends each push through them at once.
*/
export const clientSenderForAsset = async (
  access: Pick<AccessRepository, 'assetPrivate'>,
  websocket: Pick<WebsocketRepository, 'clientSend'>,
  userId: string,
  assetId: string,
) => {
  const rooms = roomsFor(
    await access.assetPrivate.getPrivatePushRecipients(userId, new Set([assetId])),
    userId,
    assetId,
  );
  return <T extends keyof ClientEventMap>(event: T, ...data: ClientEventMap[T]) => {
    if (rooms) {
      websocket.clientSend(event, rooms, ...data);
    }
  };
};

/** {@link clientSendAssets} for one photo. */
export const clientSendAsset = <T extends keyof ClientEventMap>(
  deps: Dependencies,
  event: T,
  userId: string,
  assetId: string,
  ...data: ClientEventMap[T]
): Promise<void> => clientSendAssets(deps, event, userId, [{ assetId, data }]);

/**
Whether a photo is private, for what goes out to people who are never its viewer (album emails to members, an
album's stored thumbnail in a notification). A stored cover may be private (it is kept as the owner chose it), so
what goes out to others gets a stand-in or nothing, never the stored one.
*/
export const isPrivateForOthers = async (access: Pick<AccessRepository, 'assetPrivate'>, assetId: string) => {
  const denied = await access.assetPrivate.getDeniedIds(undefined, 'asset', new Set([assetId]));
  return denied.has(assetId);
};
