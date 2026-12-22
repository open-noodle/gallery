import { BadRequestException, Injectable, NotFoundException } from '@nestjs/common';
import { OnEvent } from 'src/decorators.js';
import { AuthDto } from 'src/dtos/auth.dto.js';
import { ImmichWorker } from 'src/enum.js';
import { SupporterKeyDto, SupporterStateResponseDto } from 'src/gallery/dtos/supporter.dto.js';
import type { SupporterView } from 'src/gallery/repositories/supporter.repository.js';
import { supporterEnabled, supporterPublicKeys, supporterUrl } from 'src/gallery/utils/supporter-env.js';
import { readKeyFile, writeKeyFile } from 'src/gallery/utils/supporter-key-file.js';
import { decodeKey, recoveryCode, type SupporterDesign } from 'src/gallery/utils/supporter-key.js';
import { computeSupporterState } from 'src/gallery/utils/supporter-state.js';
import { BaseService } from 'src/services/base.service.js';

const DESIGNS: SupporterDesign[] = ['A', 'B', 'C'];
const randomInt = (max: number) => crypto.getRandomValues(new Uint32Array(1))[0] % max;
const flowerFor = (design: SupporterDesign) => (design === 'C' ? 1 + randomInt(4) : 0);
const today = () => new Date().toISOString().slice(0, 10);

// The supporter programme on this Gallery (specs/2026-12-21-supporter-program-design.md, "API").
@Injectable()
export class SupporterService extends BaseService {
  @OnEvent({ name: 'AppBootstrap', workers: [ImmichWorker.Api] })
  async onBootstrap(): Promise<void> {
    if (!supporterEnabled()) {
      return;
    }
    // A badge must never keep the Gallery from starting: storage trouble is logged and the import tried next boot.
    try {
      const publicKeys = await supporterPublicKeys();
      for (const text of await readKeyFile()) {
        const payload = await decodeKey(text, publicKeys);
        if (payload) {
          await this.supporterRepository.insertKey({
            keyId: recoveryCode(payload.keyId),
            key: text.trim().toUpperCase(),
            userId: null,
          });
        }
      }
    } catch (error) {
      this.logger.warn(`Could not import supporter keys from the key file: ${error}`);
    }
  }

  async getState(auth: AuthDto): Promise<SupporterStateResponseDto> {
    this.requireEnabled();
    const me = await this.getOrCreateView(auth.user.id);
    const state = await this.compute(me);
    if (state.nudge) {
      await this.supporterRepository.updateView(me.userId, { lastNudgeAt: new Date() });
    }
    return state;
  }

  async redeem(auth: AuthDto, dto: SupporterKeyDto): Promise<SupporterStateResponseDto> {
    this.requireEnabled();
    const key = dto.key.trim().toUpperCase();
    const payload = await decodeKey(key, await supporterPublicKeys());
    if (!payload) {
      throw new BadRequestException('This is not a valid supporter key');
    }
    const me = await this.getOrCreateView(auth.user.id);
    await this.supporterRepository.insertKey({ keyId: recoveryCode(payload.keyId), key, userId: auth.user.id });
    if (payload.months === 0) {
      await this.supporterRepository.updateView(me.userId, { gaveSmall: true, notNowAt: new Date() });
    }
    // The key is stored; the file copy is a backup the next redeem rewrites, so a failure here only logs.
    try {
      const rows = await this.supporterRepository.getKeys();
      await writeKeyFile(rows.map((row) => row.key));
    } catch (error) {
      this.logger.warn(`Could not write the supporter key file: ${error}`);
    }
    return this.compute((await this.supporterRepository.getView(me.userId)) ?? me);
  }

  async notNow(auth: AuthDto): Promise<void> {
    this.requireEnabled();
    await this.getOrCreateView(auth.user.id);
    await this.supporterRepository.updateView(auth.user.id, { notNowAt: new Date() });
  }

  /** The page was opened: on a later day than last time, move to the next design. */
  async opened(auth: AuthDto): Promise<void> {
    this.requireEnabled();
    const me = await this.getOrCreateView(auth.user.id);
    const day = today();
    if (me.lastOpenedDay === day) {
      return;
    }
    if (!me.lastOpenedDay) {
      await this.supporterRepository.updateView(me.userId, { lastOpenedDay: day });
      return;
    }
    const design = DESIGNS[(DESIGNS.indexOf(me.design as SupporterDesign) + 1) % DESIGNS.length];
    await this.supporterRepository.updateView(me.userId, { design, flower: flowerFor(design), lastOpenedDay: day });
  }

  private requireEnabled() {
    if (!supporterEnabled()) {
      throw new NotFoundException();
    }
  }

  private async getOrCreateView(userId: string): Promise<SupporterView> {
    const existing = await this.supporterRepository.getView(userId);
    if (existing) {
      return existing;
    }
    const design = DESIGNS[randomInt(DESIGNS.length)];
    return this.supporterRepository.createView({ userId, firstSeenAt: new Date(), design, flower: flowerFor(design) });
  }

  private async compute(me: SupporterView): Promise<SupporterStateResponseDto> {
    const [{ server }, rows, users, publicKeys] = await Promise.all([
      this.getConfig({ withCache: true }),
      this.supporterRepository.getKeys(),
      this.userRepository.getList(),
      supporterPublicKeys(),
    ]);
    const keys = [];
    for (const row of rows) {
      const payload = await decodeKey(row.key, publicKeys);
      if (payload) {
        keys.push({ issuedDay: payload.issuedDay, months: payload.months, userId: row.userId });
      }
    }
    const state = computeSupporterState({
      now: new Date(),
      keys,
      me: {
        userId: me.userId,
        firstSeenAt: new Date(me.firstSeenAt as unknown as string),
        notNowAt: me.notNowAt ? new Date(me.notNowAt as unknown as string) : null,
        design: me.design as SupporterDesign,
        flower: me.flower,
        lastNudgeAt: me.lastNudgeAt ? new Date(me.lastNudgeAt as unknown as string) : null,
        gaveSmall: me.gaveSmall,
      },
      publicUsers: server.publicUsers,
      userNames: Object.fromEntries(users.map((user) => [user.id, user.name])),
    });
    return { ...state, checkoutUrl: supporterUrl() };
  }
}
