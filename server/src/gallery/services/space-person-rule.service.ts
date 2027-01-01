import {
  BadRequestException,
  ConflictException,
  ForbiddenException,
  Injectable,
  NotFoundException,
} from '@nestjs/common';
import z from 'zod';
import { OnEvent } from 'src/decorators.js';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import { ImmichWorker } from 'src/enum.js';
import type {
  SpacePersonDecisionDto,
  SpacePersonDecisionsDto,
  SpacePersonMatchesDto,
  SpacePersonMatchesQueryDto,
  SpacePersonProfilesDto,
  SpacePersonProfilesQueryDto,
  SpacePersonRuleDto,
  SpacePersonRuleRevisionDto,
  SpacePersonRuleSetDto,
} from 'src/gallery/dtos/space-person-rule.dto.js';
import { applySpacePersonDecision, consumeEvaluation } from 'src/gallery/repositories/space-person-decisions.js';
import {
  enqueueExistingPhotos,
  existingRemaining,
  matchPage,
  pendingCount,
  type ActiveRule,
} from 'src/gallery/repositories/space-person-matches.js';
import type { Rule, RuleAccess, RuleTransaction } from 'src/gallery/repositories/space-person-rule.repository.js';
import { isSpacePersonAutoAddEnabled } from 'src/gallery/utils/space-person-auto-add.js';
import { dispatchSpacePersonEvents } from 'src/gallery/utils/space-person-delivery.js';
import { BaseService } from 'src/services/base.service.js';
import { isFacialRecognitionEnabled } from 'src/utils/misc.js';

const isActive = (rule?: Rule): rule is ActiveRule => rule?.state === 'active' && !!rule.personGroupId;

@Injectable()
export class SpacePersonRuleService extends BaseService {
  @OnEvent({ name: 'AppBootstrap', workers: [ImmichWorker.Microservices] })
  async onBootstrap(): Promise<void> {
    if (!isSpacePersonAutoAddEnabled()) {
      await this.spacePersonRuleRepository.pauseAll();
    }
  }

  private authorized<T>(
    auth: AuthDto,
    spaceId: string,
    operation: 'configure' | 'decide' | 'read',
    run: (trx: RuleTransaction, access: RuleAccess) => Promise<T>,
  ): Promise<T> {
    return this.spacePersonRuleRepository.transaction(async (trx) => {
      if (!isSpacePersonAutoAddEnabled()) {
        throw new NotFoundException();
      }
      if (!auth.session || auth.apiKey || auth.sharedLink) {
        throw new ForbiddenException();
      }
      const access = await this.spacePersonRuleRepository.access(trx, { spaceId, userId: auth.user.id }, operation);
      if (!access) {
        throw new ForbiddenException();
      }
      return run(trx, access);
    });
  }

  private async describe(trx: RuleTransaction, rule?: Rule): Promise<SpacePersonRuleDto> {
    if (!rule) {
      return {
        supportsIncludeExisting: true,
        existingRemaining: 0,
        state: 'off',
        revision: null,
        mode: 'review',
        profile: null,
        enabledAt: null,
        pendingCount: 0,
      };
    }
    const profile = rule.personGroupId
      ? await this.spacePersonRuleRepository
          .profiles(trx, rule.userId)
          .where('person.personGroupId', '=', rule.personGroupId)
          .executeTakeFirst()
      : null;
    return {
      supportsIncludeExisting: true,
      existingRemaining:
        profile && isActive(rule) && rule.mode === 'automatic' ? await existingRemaining(trx, rule) : 0,
      state: profile ? rule.state : 'needsSelection',
      profile: profile ?? null,
      revision: rule.revision,
      mode: rule.mode,
      enabledAt: rule.enabledAt?.toISOString() ?? null,
      pendingCount: profile && isActive(rule) ? await pendingCount(trx, rule) : 0,
    };
  }

  get(auth: AuthDto, spaceId: string): Promise<SpacePersonRuleDto> {
    return this.authorized(auth, spaceId, 'read', (trx, { rule }) => this.describe(trx, rule));
  }

  profiles(
    auth: AuthDto,
    spaceId: string,
    { search, cursor, limit = 40 }: SpacePersonProfilesQueryDto,
  ): Promise<SpacePersonProfilesDto> {
    return this.authorized(auth, spaceId, 'read', async (trx, { userId }) => {
      if (cursor && !z.uuid().safeParse(cursor).success) {
        throw new BadRequestException('Invalid profile cursor');
      }
      const rows = await this.spacePersonRuleRepository
        .profiles(trx, userId)
        .$if(!!search, (qb) => qb.where('person.name', 'ilike', '%' + search + '%'))
        .$if(!!cursor, (qb) => qb.where('person.personGroupId', '>', cursor!))
        .orderBy('person.personGroupId')
        .limit(limit + 1)
        .execute();
      return { items: rows.slice(0, limit), nextCursor: rows.length > limit ? rows[limit - 1].personGroupId : null };
    });
  }

  async set(auth: AuthDto, spaceId: string, dto: SpacePersonRuleSetDto): Promise<SpacePersonRuleDto> {
    const result = await this.change(auth, spaceId, dto.expectedRevision, dto);
    if (dto.includeExisting && result.existingRemaining) {
      await dispatchSpacePersonEvents(this.spacePersonDeliveryRepository, this.jobRepository, this.logger);
    }
    return result;
  }

  pause(auth: AuthDto, spaceId: string, dto: SpacePersonRuleRevisionDto): Promise<SpacePersonRuleDto> {
    return this.change(auth, spaceId, dto.expectedRevision, 'pause');
  }

  remove(auth: AuthDto, spaceId: string, dto: SpacePersonRuleRevisionDto): Promise<SpacePersonRuleDto> {
    return this.change(auth, spaceId, dto.expectedRevision, 'remove');
  }

  private change(
    auth: AuthDto,
    spaceId: string,
    expected: string | null,
    command: SpacePersonRuleSetDto | 'pause' | 'remove',
  ): Promise<SpacePersonRuleDto> {
    return this.authorized(auth, spaceId, 'configure', async (trx, access) => {
      const { rule, userId } = access;
      if (!rule && command === 'remove') {
        return this.describe(trx);
      }
      if ((rule?.revision ?? null) !== expected) {
        throw new ConflictException('Rule changed');
      }
      if (command === 'pause' && !isActive(rule)) {
        return this.describe(trx, rule);
      }
      if (typeof command !== 'string') {
        if (command.includeExisting && command.mode !== 'automatic') {
          throw new BadRequestException('Including existing photos requires automatic sharing');
        }
        if (!(await this.spacePersonRuleRepository.lockProfile(trx, userId, command.personGroupId))) {
          throw new BadRequestException('Profile unavailable');
        }
        if (
          !command.includeExisting &&
          isActive(rule) &&
          rule.personGroupId === command.personGroupId &&
          rule.mode === command.mode
        ) {
          return this.describe(trx, rule);
        }
        const config = command.mode === 'automatic' ? await this.getConfig({ withCache: true }) : null;
        if (config && !isFacialRecognitionEnabled(config.machineLearning)) {
          throw new ConflictException('Facial recognition is disabled');
        }
      }
      const updated = await this.spacePersonRuleRepository.configure(trx, access, command);
      if (typeof command !== 'string' && command.includeExisting && isActive(updated)) {
        await enqueueExistingPhotos(trx, updated);
      }
      return this.describe(trx, updated);
    });
  }

  matches(auth: AuthDto, spaceId: string, dto: SpacePersonMatchesQueryDto): Promise<SpacePersonMatchesDto> {
    return this.authorized(auth, spaceId, 'read', async (trx, { rule }) => {
      if (
        !isActive(rule) ||
        !(await this.spacePersonRuleRepository.lockProfile(trx, rule.userId, rule.personGroupId))
      ) {
        throw new ConflictException('Inactive rule');
      }
      return matchPage(trx, rule, dto);
    });
  }

  async decide(auth: AuthDto, spaceId: string, dto: SpacePersonDecisionDto): Promise<SpacePersonDecisionsDto> {
    const items: SpacePersonDecisionsDto['items'] = [];
    for (const item of dto.items) {
      try {
        const result = await this.authorized(auth, spaceId, 'decide', async (trx, { rule, faceRecognitionEnabled }) => {
          if (
            !isActive(rule) ||
            rule.revision !== dto.expectedRevision ||
            !(await this.spacePersonRuleRepository.lockProfile(trx, rule.userId, rule.personGroupId))
          ) {
            throw new ConflictException('Rule changed');
          }
          return applySpacePersonDecision(trx, this.sharedSpaceRepository, {
            rule,
            faceRecognitionEnabled,
            item,
            source: dto.source,
            action: dto.action,
          });
        });
        items.push({ assetId: item.assetId, result });
      } catch (error) {
        if (items.length === 0) {
          throw error;
        }
        const stale = error instanceof ForbiddenException || error instanceof ConflictException;
        if (!stale) {
          this.logger.error('Failed to process a selected photo in a personal sharing rule', error);
        }
        items.push({ assetId: item.assetId, result: stale ? 'stale' : 'unavailable' });
      }
    }
    if (items.some((item) => item.result === 'published')) {
      void dispatchSpacePersonEvents(this.spacePersonDeliveryRepository, this.jobRepository, this.logger);
    }
    return { items };
  }

  async evaluate(eventId: string): Promise<void> {
    await this.spacePersonRuleRepository.transaction(async (trx) => {
      const event = await consumeEvaluation(trx, eventId);
      if (!event?.faceId || !event.faceUpdateId || !isSpacePersonAutoAddEnabled()) {
        return;
      }
      const access = await this.spacePersonRuleRepository.access(trx, event, 'decide');
      const rule = access?.rule;
      if (
        !access ||
        !isActive(rule) ||
        rule.revision !== event.revision ||
        (event.kind === 'backfill' && rule.mode !== 'automatic') ||
        !(await this.spacePersonRuleRepository.lockProfile(trx, rule.userId, rule.personGroupId))
      ) {
        return;
      }
      const item = { assetId: event.assetId, faceId: event.faceId, faceUpdateId: event.faceUpdateId };
      await applySpacePersonDecision(trx, this.sharedSpaceRepository, {
        rule,
        faceRecognitionEnabled: access.faceRecognitionEnabled,
        item,
        source: event.kind === 'backfill' ? 'preview' : 'evaluate',
        action: event.kind === 'backfill' ? 'approve' : 'evaluate',
      });
    });
  }
}
