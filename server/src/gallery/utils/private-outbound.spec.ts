import {
  clientSendAsset,
  clientSendAssets,
  clientSenderForAsset,
  isPrivateForOthers,
} from 'src/gallery/utils/private-outbound.js';
import type { AccessRepository } from 'src/repositories/access.repository.js';
import type { WebsocketRepository } from 'src/repositories/websocket.repository.js';
import { JobService } from 'src/services/job.service.js';
import { newUuid } from 'test/small.factory.js';
import { newTestService } from 'test/utils.js';

const setup = () => {
  const { mocks } = newTestService(JobService);
  const access = mocks.access as unknown as AccessRepository;
  const deps = { access, websocket: mocks.websocket as unknown as WebsocketRepository };
  return { mocks, access, deps };
};

describe(clientSendAssets.name, () => {
  it('sends a photo that is not private to the user room, as before', async () => {
    const { mocks, deps } = setup();
    const userId = newUuid();
    const assetId = newUuid();

    await clientSendAsset(deps, 'on_asset_hidden', userId, assetId, assetId);

    expect(mocks.websocket.clientSend).toHaveBeenCalledExactlyOnceWith('on_asset_hidden', userId, assetId);
  });

  it("sends the owner's private photo only to their unlocked sessions, never the user room", async () => {
    const { mocks, deps } = setup();
    const userId = newUuid();
    const assetId = newUuid();
    const sessionIds = [newUuid(), newUuid()];
    mocks.access.assetPrivate.getPrivatePushRecipients.mockResolvedValue({
      privateIds: new Set([assetId]),
      ownedIds: new Set([assetId]),
      sessionIds,
    });

    await clientSendAsset(deps, 'on_asset_hidden', userId, assetId, assetId);

    expect(mocks.access.assetPrivate.getPrivatePushRecipients).toHaveBeenCalledWith(userId, new Set([assetId]));
    expect(mocks.websocket.clientSend).toHaveBeenCalledExactlyOnceWith('on_asset_hidden', sessionIds, assetId);
  });

  it('sends nothing while no session of the owner is unlocked (socket.io would broadcast an empty room list)', async () => {
    const { mocks, deps } = setup();
    const assetId = newUuid();
    mocks.access.assetPrivate.getPrivatePushRecipients.mockResolvedValue({
      privateIds: new Set([assetId]),
      ownedIds: new Set([assetId]),
      sessionIds: [],
    });

    await clientSendAsset(deps, 'on_asset_hidden', newUuid(), assetId, assetId);

    expect(mocks.websocket.clientSend).not.toHaveBeenCalled();
  });

  it("sends someone else's private photo to nobody, even on an unlocked session", async () => {
    const { mocks, deps } = setup();
    const assetId = newUuid();
    mocks.access.assetPrivate.getPrivatePushRecipients.mockResolvedValue({
      privateIds: new Set([assetId]),
      ownedIds: new Set(),
      sessionIds: [newUuid()],
    });

    await clientSendAsset(deps, 'on_asset_hidden', newUuid(), assetId, assetId);

    expect(mocks.websocket.clientSend).not.toHaveBeenCalled();
  });

  it('routes each photo of a batch on its own, with one lookup', async () => {
    const { mocks, deps } = setup();
    const userId = newUuid();
    const [publicId, privateId] = [newUuid(), newUuid()];
    const sessionId = newUuid();
    mocks.access.assetPrivate.getPrivatePushRecipients.mockResolvedValue({
      privateIds: new Set([privateId]),
      ownedIds: new Set([privateId]),
      sessionIds: [sessionId],
    });

    await clientSendAssets(deps, 'on_asset_hidden', userId, [
      { assetId: publicId, data: [publicId] },
      { assetId: privateId, data: [privateId] },
    ]);

    expect(mocks.access.assetPrivate.getPrivatePushRecipients).toHaveBeenCalledTimes(1);
    expect(mocks.websocket.clientSend).toHaveBeenCalledWith('on_asset_hidden', userId, publicId);
    expect(mocks.websocket.clientSend).toHaveBeenCalledWith('on_asset_hidden', [sessionId], privateId);
    expect(mocks.websocket.clientSend).toHaveBeenCalledTimes(2);
  });

  it('does nothing for an empty batch', async () => {
    const { mocks, deps } = setup();

    await clientSendAssets(deps, 'on_asset_hidden', newUuid(), []);

    expect(mocks.access.assetPrivate.getPrivatePushRecipients).not.toHaveBeenCalled();
    expect(mocks.websocket.clientSend).not.toHaveBeenCalled();
  });
});

describe(clientSenderForAsset.name, () => {
  it('sends every push about a photo that is not private to the user room, after one lookup', async () => {
    const { mocks, access, deps } = setup();
    const userId = newUuid();
    const assetId = newUuid();

    const send = await clientSenderForAsset(access, deps.websocket, userId, assetId);
    send('on_asset_hidden', assetId);
    send('on_asset_trash', [assetId]);

    expect(mocks.access.assetPrivate.getPrivatePushRecipients).toHaveBeenCalledExactlyOnceWith(
      userId,
      new Set([assetId]),
    );
    expect(mocks.websocket.clientSend).toHaveBeenCalledWith('on_asset_hidden', userId, assetId);
    expect(mocks.websocket.clientSend).toHaveBeenCalledWith('on_asset_trash', userId, [assetId]);
    expect(mocks.websocket.clientSend).toHaveBeenCalledTimes(2);
  });

  it("sends the owner's private photo only to their unlocked sessions, and nothing while none is", async () => {
    const { mocks, access, deps } = setup();
    const userId = newUuid();
    const assetId = newUuid();
    const sessionIds = [newUuid()];
    mocks.access.assetPrivate.getPrivatePushRecipients.mockResolvedValueOnce({
      privateIds: new Set([assetId]),
      ownedIds: new Set([assetId]),
      sessionIds,
    });

    const send = await clientSenderForAsset(access, deps.websocket, userId, assetId);
    send('on_asset_hidden', assetId);
    send('on_asset_trash', [assetId]);

    expect(mocks.websocket.clientSend).toHaveBeenCalledWith('on_asset_hidden', sessionIds, assetId);
    expect(mocks.websocket.clientSend).toHaveBeenCalledWith('on_asset_trash', sessionIds, [assetId]);
    expect(mocks.websocket.clientSend).toHaveBeenCalledTimes(2);

    mocks.websocket.clientSend.mockClear();
    mocks.access.assetPrivate.getPrivatePushRecipients.mockResolvedValueOnce({
      privateIds: new Set([assetId]),
      ownedIds: new Set([assetId]),
      sessionIds: [],
    });

    const locked = await clientSenderForAsset(access, deps.websocket, userId, assetId);
    locked('on_asset_hidden', assetId);

    expect(mocks.websocket.clientSend).not.toHaveBeenCalled();
  });
});

describe(isPrivateForOthers.name, () => {
  it('asks with no viewer, so any private photo counts', async () => {
    const { mocks, access } = setup();
    const assetId = newUuid();
    mocks.access.assetPrivate.getDeniedIds.mockResolvedValue(new Set([assetId]));

    await expect(isPrivateForOthers(access, assetId)).resolves.toBe(true);
    expect(mocks.access.assetPrivate.getDeniedIds).toHaveBeenCalledWith(undefined, 'asset', new Set([assetId]));
  });

  it('is false for a photo that is not private', async () => {
    const { access } = setup();

    await expect(isPrivateForOthers(access, newUuid())).resolves.toBe(false);
  });
});
