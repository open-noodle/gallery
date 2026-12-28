import { BadRequestException, ForbiddenException, Injectable } from '@nestjs/common';
import { chunk } from 'lodash-es';
import { DateTime } from 'luxon';
import { OnEvent } from 'src/decorators.js';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import { AssetVisibility, ImmichWorker, Permission } from 'src/enum.js';
import {
  AssetPrivateUpdateDto,
  PrivateModeAlbumResponseDto,
  PrivateModeReleaseDto,
  PrivateModeReleaseTarget,
  PrivateModeResponseDto,
  PrivateModeUnlockDto,
  PrivateModeUpdateDto,
} from 'src/gallery/dtos/private-mode.dto.js';
import { applyVisibilityTransitionSideEffects } from 'src/gallery/services/asset-visibility-transition.service.js';
import type { ArgOf } from 'src/repositories/event.repository.js';
import { Resource } from 'src/resource-paths.js';
import { BaseService } from 'src/services/base.service.js';

/** How many photos one step of the way back releases (each statement names them a few times, under Postgres' limit). */
const RELEASE_BATCH_SIZE = 5000;

/** How long after marking a locked session may still undo it. */
export const UNDO_WINDOW_SECONDS = 120;

/** The unlock that applies: the user's choice, no longer than the admin allows. Null means until locked. */
export const effectiveUnlockMinutes = (choice: number | null, cap: number | null): number | null => {
  if (cap === null) {
    return choice;
  }
  return choice === null ? cap : Math.min(choice, cap);
};

/**
Private mode (specs/2026-12-27-private-mode-design.md, "Unlock" and "Settings and API"). The setting gates only these
controls; the check in src/gallery/utils/asset-private.ts never reads it, so turning it off can't expose anything.
*/
@Injectable()
export class PrivateModeService extends BaseService {
  /**
  Changing the password locks private mode on the session that changed it too. Upstream signs out the user's other
  sessions, which removes their unlock with them (the cascade), and keeps this one.
  */
  @OnEvent({ name: 'AuthChangePassword' })
  async onAuthChangePassword({ userId, currentSessionId }: ArgOf<'AuthChangePassword'>): Promise<void> {
    if (!currentSessionId || !(await this.privateModeRepository.getUnlock(currentSessionId))) {
      return;
    }
    await this.privateModeRepository.lock(currentSessionId);
    this.notifyState({ user: { id: userId } }, true);
  }

  /**
  Lowering the admin's cap shortens the unlocks already granted: each ends when the new cap would have ended it,
  counted from when it began, and one past that ends now. Raising it, or removing it, leaves them as they are; the
  next unlock gets the new limit.
  */
  @OnEvent({ name: 'ConfigUpdate', workers: [ImmichWorker.Microservices], server: true })
  async onConfigUpdate({ newConfig, oldConfig }: ArgOf<'ConfigUpdate'>): Promise<void> {
    const cap = newConfig.server.privateModeMaxUnlockMinutes;
    const before = oldConfig.server.privateModeMaxUnlockMinutes;
    if (cap === null || (before !== null && cap >= before)) {
      return;
    }
    const userIds = await this.privateModeRepository.capUnlocks(cap);
    for (const userId of userIds) {
      this.notifyState({ user: { id: userId } }, true);
    }
  }

  async getState(auth: AuthDto): Promise<PrivateModeResponseDto> {
    const [settings, config, privateCount, pin] = await Promise.all([
      this.privateModeRepository.getSettings(auth.user.id),
      this.getConfig({ withCache: true }),
      this.privateModeRepository.countPrivate(auth.user.id),
      this.userRepository.getForPinCode(auth.user.id),
    ]);
    const unlock = this.isSessionUser(auth) ? await this.privateModeRepository.getUnlock(auth.session!.id) : undefined;
    return {
      enabled: settings.enabled,
      unlockMinutes: settings.unlockMinutes,
      maxUnlockMinutes: config.server.privateModeMaxUnlockMinutes,
      unlocked: !!unlock,
      unlockedUntil: unlock?.expiresAt ? new Date(unlock.expiresAt).toISOString() : null,
      // The count is for the user's own screens: a login session, locked or not. An API key gets none.
      privateCount: this.isSessionUser(auth) ? privateCount : null,
      hasPinCode: !!pin.pinCode,
    };
  }

  async update(auth: AuthDto, dto: PrivateModeUpdateDto): Promise<PrivateModeResponseDto> {
    // A link's auth carries its owner as the user; the route already refuses links, and so does this.
    if (auth.sharedLink) {
      throw new ForbiddenException('Shared links cannot change private mode');
    }
    const settings = await this.privateModeRepository.getSettings(auth.user.id);

    if (dto.enabled === true && !settings.enabled) {
      const { pinCode } = await this.userRepository.getForPinCode(auth.user.id);
      if (!pinCode) {
        throw new BadRequestException('Private mode needs a PIN code');
      }
    }

    if (dto.enabled === false && settings.enabled) {
      const count = await this.privateModeRepository.countPrivate(auth.user.id);
      if (count > 0) {
        throw new BadRequestException(
          'Private mode cannot be turned off while photos are private: mark them as not private or move them to the Locked Folder first',
        );
      }
      if (this.isSessionUser(auth)) {
        await this.privateModeRepository.lock(auth.session!.id);
      }
    }

    if (dto.unlockMinutes !== undefined) {
      // How long an unlock lasts is part of the lock, so changing it takes the PIN: a session that is unlocked. That
      // holds while private mode is off too (nothing is unlocked then, so the choice cannot change), or a locked
      // session could turn it off, choose "until I lock" and turn it on again.
      if (dto.unlockMinutes !== settings.unlockMinutes) {
        await this.requireUnlocked(auth);
      }
      const { server } = await this.getConfig({ withCache: true });
      const cap = server.privateModeMaxUnlockMinutes;
      if (cap !== null && (dto.unlockMinutes === null || dto.unlockMinutes > cap)) {
        throw new BadRequestException(`The server allows unlocking for at most ${cap} minutes`);
      }
    }

    await this.privateModeRepository.upsertSettings(auth.user.id, {
      ...(dto.enabled !== undefined && { enabled: dto.enabled }),
      ...(dto.unlockMinutes !== undefined && { unlockMinutes: dto.unlockMinutes }),
    });
    this.notifyState(auth);
    return this.getState(auth);
  }

  async unlock(auth: AuthDto, dto: PrivateModeUnlockDto): Promise<PrivateModeResponseDto> {
    const sessionId = this.requireSession(auth);
    const settings = await this.privateModeRepository.getSettings(auth.user.id);
    if (!settings.enabled) {
      throw new BadRequestException('Private mode is off');
    }

    const user = await this.userRepository.getForPinCode(auth.user.id);
    if (!user.pinCode) {
      throw new BadRequestException('User does not have a PIN code');
    }
    if (!this.cryptoRepository.compareBcrypt(dto.pinCode, user.pinCode)) {
      throw new BadRequestException('Wrong PIN code');
    }

    const { server } = await this.getConfig({ withCache: true });
    const minutes = effectiveUnlockMinutes(settings.unlockMinutes, server.privateModeMaxUnlockMinutes);
    const expiresAt = minutes === null ? null : DateTime.now().plus({ minutes }).toJSDate();
    await this.privateModeRepository.unlock(sessionId, expiresAt);
    this.notifyState(auth, true);
    return this.getState(auth);
  }

  async lock(auth: AuthDto): Promise<PrivateModeResponseDto> {
    const sessionId = this.requireSession(auth);
    await this.privateModeRepository.lock(sessionId);
    this.notifyState(auth, true);
    return this.getState(auth);
  }

  /**
  The share notices ("N private photos in this album won't be shown on the link"): how many of the caller's own
  private photos are in an album they can read. A login session only, locked or not, like the count in the settings;
  API keys and shared links get no count.
  */
  async getAlbumPrivateCount(auth: AuthDto, albumId: string): Promise<PrivateModeAlbumResponseDto> {
    if (!this.isSessionUser(auth)) {
      throw new ForbiddenException('Only a login session gets the private count');
    }
    await this.requireAccess({ auth, permission: Permission.AlbumRead, ids: [albumId] });
    return { privateCount: await this.privateModeRepository.countPrivateInAlbum(auth.user.id, albumId) };
  }

  /** "Mark all as not private" or "Move all to the Locked Folder", which turning private mode off needs first. */
  async release(auth: AuthDto, dto: PrivateModeReleaseDto): Promise<PrivateModeResponseDto> {
    const sessionId = this.requireSession(auth);
    const settings = await this.privateModeRepository.getSettings(auth.user.id);
    if (!settings.enabled) {
      throw new BadRequestException('Private mode is off');
    }
    if (!(await this.privateModeRepository.getUnlock(sessionId))) {
      throw new ForbiddenException('Unlock private mode first');
    }
    await this.releasePrivatePhotos(auth.user.id, dto.to);
    this.notifyState(auth, true);
    return this.getState(auth);
  }

  async setPrivate(auth: AuthDto, dto: AssetPrivateUpdateDto): Promise<void> {
    if (auth.sharedLink) {
      throw new ForbiddenException('Shared links cannot mark photos private');
    }
    const settings = await this.privateModeRepository.getSettings(auth.user.id);
    if (!settings.enabled) {
      throw new BadRequestException('Private mode is off');
    }

    const requested = [...new Set(dto.ids)];

    // Unmarking shows the photos to everyone they are shared with, so it takes the PIN: a session that is unlocked.
    // Marking only hides, and works while locked; its Undo may unmark, locked, what was marked moments ago.
    const isUndo = !dto.isPrivate && (await this.requireUnmarkAllowed(auth, requested)) === 'undo';

    const owned = await this.privateModeRepository.getOwnedWithVideoHalves(auth.user.id, requested);
    const ownedSet = new Set(owned);
    if (requested.some((id) => !ownedSet.has(id))) {
      throw new ForbiddenException('Only the owner can mark a photo private');
    }

    if (dto.isPrivate) {
      await this.privateModeRepository.markPrivate(owned);
    } else {
      await this.privateModeRepository.unmarkPrivate(isUndo ? await this.markedMomentsAgo(owned) : owned);
    }

    this.resourceRepository.send({
      userIds: [auth.user.id],
      changed: [
        Resource.assets(),
        Resource.mapMarkers(),
        Resource.albums(),
        Resource.memories(),
        Resource.privateMode(),
      ],
    });
  }

  /**
  The way back, for one user or (no user) everyone: `immich-admin private-photos`, `switch-to-immich` and the
  settings page. Locked: each photo moves to its owner's Locked Folder as Immich's own move does (the still becomes
  Locked and leaves every album; a Live Photo's hidden video half stays hidden), then the flag goes. Ordinary: the
  flag goes. Returns how many photos (not video halves) were released.
  */
  async releasePrivatePhotos(userId: string | undefined, to: PrivateModeReleaseTarget): Promise<number> {
    const ids = await this.privateModeRepository.getPrivateIds(userId);
    let released = 0;
    // In batches: the way back for a whole server can name more photos than one statement may.
    for (const batch of chunk(ids, RELEASE_BATCH_SIZE)) {
      released += await this.releaseBatch(batch, to);
    }
    return released;
  }

  private async releaseBatch(ids: string[], to: PrivateModeReleaseTarget): Promise<number> {
    const assets = await this.assetRepository.getByIds(ids);
    const stills = assets.filter((asset) => asset.visibility !== AssetVisibility.Hidden);

    if (to === PrivateModeReleaseTarget.Locked && stills.length > 0) {
      const stillIds = stills.map(({ id }) => id);
      const prior = new Map(stills.map((asset) => [asset.id, asset.visibility]));
      await this.assetRepository.updateAll(stillIds, { visibility: AssetVisibility.Locked });
      await applyVisibilityTransitionSideEffects(
        { albumRepository: this.albumRepository, sharedSpaceRepository: this.sharedSpaceRepository },
        stillIds,
        AssetVisibility.Locked,
        prior,
      );
    }

    await this.privateModeRepository.unmarkPrivate(ids);
    return stills.length;
  }

  /** Users with private photos, for the admin command and the switch check. */
  getOwnersWithPrivatePhotos() {
    return this.privateModeRepository.getOwnersWithPrivatePhotos();
  }

  /**
  What an Undo unmarks: only what was marked moments ago, so a video half marked long before (under a still that was
  not private when they were linked) stays private when its still's mark is undone.
  */
  private async markedMomentsAgo(ids: string[]): Promise<string[]> {
    const recent = await this.privateModeRepository.getMarkedSince(ids, UNDO_WINDOW_SECONDS);
    return ids.filter((id) => recent.has(id));
  }

  private async requireUnlocked(auth: AuthDto) {
    if (!this.isSessionUser(auth) || !(await this.privateModeRepository.getUnlock(auth.session!.id))) {
      throw new ForbiddenException('Unlock private mode first');
    }
  }

  /** Whether this unmark may run: on an unlocked session, or locked as the Undo of a mark made moments ago. */
  private async requireUnmarkAllowed(auth: AuthDto, ids: string[]): Promise<'unlocked' | 'undo'> {
    if (!this.isSessionUser(auth)) {
      throw new ForbiddenException('Unlock private mode first');
    }
    if (await this.privateModeRepository.getUnlock(auth.session!.id)) {
      return 'unlocked';
    }
    const recent = await this.privateModeRepository.getMarkedSince(ids, UNDO_WINDOW_SECONDS);
    if (ids.some((id) => !recent.has(id))) {
      throw new ForbiddenException('Unlock private mode first');
    }
    return 'undo';
  }

  private isSessionUser(auth: AuthDto) {
    return !!auth.session && !auth.sharedLink && !auth.apiKey;
  }

  private requireSession(auth: AuthDto): string {
    if (!this.isSessionUser(auth)) {
      throw new BadRequestException('Private mode can only be unlocked with a session token');
    }
    return auth.session!.id;
  }

  /**
  Every tab of the user re-reads the state; on a lock or unlock the auth status and the lists too. An unlock that runs
  out sends nothing: each tab knows `privateUnlockedUntil` and reloads when its countdown ends.
  */
  private notifyState(auth: { user: { id: string } }, listsChanged = false) {
    this.resourceRepository.send({
      userIds: [auth.user.id],
      changed: listsChanged
        ? [
            Resource.authStatus(),
            Resource.privateMode(),
            Resource.assets(),
            Resource.mapMarkers(),
            Resource.albums(),
            Resource.memories(),
          ]
        : [Resource.privateMode()],
    });
  }
}
