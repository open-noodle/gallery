import { BadRequestException, Injectable, NotFoundException } from '@nestjs/common';
import { DateTime } from 'luxon';
import { OnJob } from 'src/decorators.js';
import { AuthDto } from 'src/dtos/auth.dto.js';
import {
  AssetType,
  CreationLook,
  CreationMake,
  CreationStatus,
  CreationWhen,
  JobName,
  JobStatus,
  QueueName,
} from 'src/enum.js';
import {
  CreationPreviewResponseDto,
  CreationRecipeDto,
  CreationResponseDto,
  CreationRuleCreateDto,
  CreationRuleResponseDto,
  CreationRuleUpdateDto,
  CreationUpdateDto,
} from 'src/gallery/dtos/creation.dto.js';
import type {
  CreationOwner,
  CreationPhoto,
  CreationPhotoFilter,
  CreationRuleRow,
} from 'src/gallery/repositories/creation.repository.js';
import { MemoryThemeSearchAdapter } from 'src/gallery/services/memory-rules/theme-search.adapter.js';
import type { ThemeSearchPort } from 'src/gallery/services/memory-rules/theme-search.port.js';
import { inferHome, isAwayFromHome } from 'src/gallery/services/memory-rules/trip.util.js';
import {
  FIXED_RULES,
  MAX_OPEN,
  MAX_OWN_RULES,
  NEW_DAYS,
  OFTEN_DAYS,
  OPEN_DAYS,
  PHOTO_COUNT,
  PREVIEW_DAYS,
  THEN_DAYS,
  findBurst,
  isKnownMake,
  oneOfEachMoment,
  oneOfEachYear,
  recipeProblem,
  spread,
  type CreationRecipe,
} from 'src/gallery/utils/creations.js';
import { BaseService } from 'src/services/base.service.js';
import { hexOrBufferToBase64 } from 'src/utils/bytes.js';
import { getPreferences } from 'src/utils/preferences.js';

type Found = { photos: CreationPhoto[]; place: string | null };
type Search = {
  owner: CreationOwner;
  recipe: Pick<CreationRecipe, 'when' | 'make' | 'personId' | 'words'>;
  /** What counts as new. */
  from: Date;
  before: Date;
  /** The rule, so photos it used before are left out. */
  ruleId?: string;
};

const TRIP_MIN_PHOTOS = 7;
const TRIP_MIN_DAYS = 2;
/** Matches for some words, and spots for a then and now, looked at before giving up. */
const MAX_MATCHES = 50;
const MAX_SPOTS = 12;
const MAX_SCANNED = 5000;

const isVideo = ({ type }: CreationPhoto) => type === AssetType.Video;
/** A film shows its photos as they are. */
const lookFor = (make: CreationMake, look: CreationLook) => (make === CreationMake.Film ? CreationLook.None : look);
const placeOf = ({ city, country }: { city: string | null; country: string | null }) => city ?? country;

const madeAt = ({ lastMadeAt }: { lastMadeAt: Date | null }) => lastMadeAt?.getTime() ?? 0;
const isOver = ({ lastDate }: { lastDate: Date }) =>
  DateTime.fromJSDate(lastDate) < DateTime.utc().startOf('day').minus({ days: 1 });

/** The rule as it applies: of a fixed one the row holds only the switch. */
const effective = <T extends CreationRuleRow>(row: T): T => {
  const fixed = row.fixedKey ? FIXED_RULES[row.fixedKey] : undefined;
  return fixed ? { ...row, ...fixed, isEnabled: row.isEnabled } : row;
};

const mapRule = (row: CreationRuleRow): CreationRuleResponseDto => {
  const { id, fixedKey, name, when, personId, words, make, look, often, isEnabled } = effective(row);
  return { id, fixedKey, name, when, personId, words, make, look, often, isEnabled };
};

const mapFound = ({ photos, place }: Found): CreationPreviewResponseDto => ({
  photos: photos.map(({ id, localDateTime, thumbhash, type, width, height, duration }) => ({
    id,
    takenAt: localDateTime,
    thumbhash: thumbhash ? hexOrBufferToBase64(thumbhash) : null,
    width,
    height,
    // An animated photo has a length too.
    duration: type === AssetType.Video ? (duration ?? 0) : null,
  })),
  place,
});

/**
Creations (specs/2026-12-24-creations-design.md): rules that suggest something made of a person's own photos. The job
stores a recipe, the client draws it, and a file exists only once it is saved.
*/
@Injectable()
export class CreationService extends BaseService {
  @OnJob({ name: JobName.CreationGenerate, queue: QueueName.BackgroundTask })
  async handleGenerate(): Promise<JobStatus> {
    const now = DateTime.utc();
    await this.creationRepository.deleteOld(now.minus({ years: 1 }).toJSDate());
    const search = this.createThemeSearch();
    for (const user of await this.userRepository.getList({ withDeleted: false })) {
      if (!getPreferences(user.metadata ?? []).memories.enabled) {
        continue;
      }
      try {
        await this.suggestOne(await this.ownerOf({ user }), now, search);
      } catch (error) {
        this.logger.error(`Failed to suggest a creation for ${user.id}: ${error}`);
      }
    }
    return JobStatus.Success;
  }

  async getAll(auth: AuthDto): Promise<CreationResponseDto[]> {
    const owner = await this.ownerOf(auth);
    const [open, rules] = await Promise.all([
      this.creationRepository.getOpen(owner.id, DateTime.utc().minus({ days: OPEN_DAYS }).toJSDate()),
      this.creationRepository.getRules(owner.id),
    ]);
    const ids = open.flatMap(({ assetIds }) => assetIds);
    // Checked again: since the night it was made, a photo can have been deleted, locked or hidden.
    const photos = new Map(
      (ids.length > 0 ? await this.creationRepository.getPhotos(owner, { ids, withVideos: true }) : []).map((photo) => [
        photo.id,
        photo,
      ]),
    );
    return open
      .map(({ assetIds, ...creation }) => {
        const isFilm = creation.make === CreationMake.Film;
        const rule = rules.find(({ id }) => id === creation.ruleId);
        return {
          id: creation.id,
          rule: rule ? mapRule(rule) : null,
          when: creation.when,
          make: creation.make,
          look: creation.look,
          createdAt: creation.createdAt,
          ...mapFound({
            photos: assetIds
              .map((id) => photos.get(id))
              .filter((photo) => photo !== undefined)
              .filter((photo) => isFilm || !isVideo(photo)),
            place: creation.place,
          }),
        };
      })
      .filter(({ make, photos }) => isKnownMake(make) && photos.length >= PHOTO_COUNT[make].min);
  }

  async update(auth: AuthDto, id: string, { status, assetId }: CreationUpdateDto): Promise<void> {
    const isSaved = status === CreationStatus.Saved;
    if (isSaved && assetId && !(await this.creationRepository.getOwnedAsset(auth.user.id, assetId))) {
      throw new BadRequestException('Not a photo of yours');
    }
    const savedAssetId = isSaved ? assetId : undefined;
    if (!(await this.creationRepository.answer(auth.user.id, id, { status, savedAssetId }))) {
      throw new NotFoundException('Creation not found');
    }
  }

  async getRules(auth: AuthDto): Promise<CreationRuleResponseDto[]> {
    await this.creationRepository.addFixedRules(auth.user.id);
    const rules = await this.creationRepository.getRules(auth.user.id);
    const keys = Object.keys(FIXED_RULES);
    const own = rules.filter(({ fixedKey, make }) => !fixedKey && isKnownMake(make));
    // A key or kind this version does not know belongs to a newer one.
    const fixed = rules
      .filter(({ fixedKey }) => fixedKey && keys.includes(fixedKey))
      .toSorted((left, right) => keys.indexOf(left.fixedKey!) - keys.indexOf(right.fixedKey!));
    return [...own, ...fixed].map((rule) => mapRule(rule));
  }

  async createRule(auth: AuthDto, dto: CreationRuleCreateDto): Promise<CreationRuleResponseDto> {
    const rules = await this.creationRepository.getRules(auth.user.id);
    if (rules.filter(({ fixedKey }) => !fixedKey).length >= MAX_OWN_RULES) {
      throw new BadRequestException(`You can have up to ${MAX_OWN_RULES} rules of your own`);
    }
    const recipe = await this.checkRecipe(auth, dto);
    const { name, often, isEnabled = true } = dto;
    const look = lookFor(recipe.make, dto.look);
    const ownerId = auth.user.id;
    return mapRule(await this.creationRepository.createRule({ ownerId, name, look, often, isEnabled, ...recipe }));
  }

  async updateRule(auth: AuthDto, id: string, dto: CreationRuleUpdateDto): Promise<CreationRuleResponseDto> {
    const rule = await this.findRule(auth, id);
    if (rule.fixedKey) {
      if (Object.entries(dto).some(([key, value]) => key !== 'isEnabled' && value !== undefined)) {
        throw new BadRequestException('Of this rule only the switch can be changed');
      }
      return mapRule(await this.creationRepository.updateRule(auth.user.id, id, { isEnabled: dto.isEnabled }));
    }
    const { name = rule.name, often = rule.often, isEnabled = rule.isEnabled } = dto;
    const look = lookFor(dto.make ?? rule.make, dto.look ?? rule.look);
    // Turning a rule off or on works even when its person is gone.
    const isRecipeChanged = [dto.when, dto.make, dto.personId, dto.words].some((value) => value !== undefined);
    const recipe = isRecipeChanged
      ? await this.checkRecipe(auth, {
          when: dto.when ?? rule.when,
          make: dto.make ?? rule.make,
          personId: dto.personId === undefined ? rule.personId : dto.personId,
          words: dto.words === undefined ? rule.words : dto.words,
        })
      : {};
    const update = { name, look, often, isEnabled, ...recipe };
    return mapRule(await this.creationRepository.updateRule(auth.user.id, id, update));
  }

  async deleteRule(auth: AuthDto, id: string): Promise<void> {
    const rule = await this.findRule(auth, id);
    if (rule.fixedKey) {
      throw new BadRequestException('This rule can only be turned off');
    }
    await this.creationRepository.deleteRule(auth.user.id, id);
  }

  /** What a rule would have made of the last year, before it is saved. No photos when it would have made nothing. */
  async preview(auth: AuthDto, dto: CreationRecipeDto): Promise<CreationPreviewResponseDto> {
    const recipe = await this.checkRecipe(auth, dto);
    const now = DateTime.utc();
    const found = await this.find(
      {
        owner: await this.ownerOf(auth),
        recipe,
        from: now.minus({ days: PREVIEW_DAYS }).toJSDate(),
        before: now.plus({ days: 1 }).toJSDate(),
      },
      this.createThemeSearch(),
    );
    return mapFound(found ?? { photos: [], place: null });
  }

  /** Overridable seam: tests have no machine learning. */
  protected createThemeSearch(): ThemeSearchPort {
    return new MemoryThemeSearchAdapter(
      this.machineLearningRepository,
      this.searchRepository,
      () => this.getConfig({ withCache: true }),
      this.logger,
    );
  }

  /** What somebody keeps off their timeline stays out of their creations, as it does out of the memories. */
  private async ownerOf(auth: Pick<AuthDto, 'user'>): Promise<CreationOwner> {
    const { hiddenScope, visibleSpaceIds } = await this.resolveViewerScope(auth as AuthDto, 'memories');
    return { id: auth.user.id, hiddenScope, visibleSpaceIds };
  }

  private async findRule(auth: AuthDto, id: string) {
    const rules = await this.creationRepository.getRules(auth.user.id);
    const rule = rules.find((rule) => rule.id === id);
    if (!rule) {
      throw new NotFoundException('Rule not found');
    }
    return rule;
  }

  /** The parts that decide which photos are found, without those its `when` has no use for. */
  private async checkRecipe(
    auth: AuthDto,
    { when, make, personId = null, words = null }: Omit<CreationRecipeDto, 'look'>,
  ) {
    const recipe = {
      when,
      make,
      personId: when === CreationWhen.Person ? personId : null,
      words: when === CreationWhen.Words ? words : null,
    };
    const problem = recipeProblem(recipe);
    if (problem) {
      throw new BadRequestException(problem);
    }
    if (recipe.personId && !(await this.creationRepository.getPerson(auth.user.id, recipe.personId))) {
      throw new BadRequestException('Person not found');
    }
    return recipe;
  }

  /** At most one new suggestion a day: from the rule that has waited longest, those people wrote themselves first. */
  private async suggestOne(owner: CreationOwner, now: DateTime, search: ThemeSearchPort) {
    const open = await this.creationRepository.getOpen(owner.id, now.minus({ days: OPEN_DAYS }).toJSDate());
    if (open.length >= MAX_OPEN) {
      return;
    }
    await this.creationRepository.addFixedRules(owner.id);
    const rules = await this.creationRepository.getRules(owner.id);
    const today = now.startOf('day').toJSDate();
    if (rules.some(({ lastMadeAt }) => lastMadeAt && lastMadeAt >= today)) {
      return;
    }

    const due = rules
      .filter(({ fixedKey, make }) => (fixedKey ? fixedKey in FIXED_RULES : isKnownMake(make)))
      .map((rule) => ({ ...effective(rule), lastMadeAt: rule.lastMadeAt }))
      .filter(
        (rule) =>
          rule.isEnabled &&
          // Counted in days, so a job that runs a little earlier than last time does not skip one.
          madeAt(rule) <
            now
              .startOf('day')
              .minus({ days: OFTEN_DAYS[rule.often] - 1 })
              .toMillis(),
      )
      .toSorted((left, right) => Number(!!left.fixedKey) - Number(!!right.fixedKey) || madeAt(left) - madeAt(right));

    for (const rule of due) {
      const found = await this.find(
        {
          owner,
          recipe: rule,
          ruleId: rule.id,
          from: now.minus({ days: NEW_DAYS }).toJSDate(),
          before: now.plus({ days: 1 }).toJSDate(),
        },
        search,
      );
      if (found) {
        const { when, make, look } = rule;
        await this.creationRepository.create(
          { ownerId: owner.id, ruleId: rule.id, when, make, look, place: found.place },
          found.photos.map(({ id }) => id),
        );
        return;
      }
    }
  }

  private async find(search: Search, themes: ThemeSearchPort): Promise<Found | undefined> {
    const { min, max } = PHOTO_COUNT[search.recipe.make];
    const found = await this.findPhotos(search, max, themes);
    return found && found.photos.length >= min ? { ...found, photos: found.photos.slice(0, max) } : undefined;
  }

  private async findPhotos(search: Search, count: number, themes: ThemeSearchPort): Promise<Found | undefined> {
    const { owner, recipe, from, before, ruleId } = search;
    const withVideos = recipe.make === CreationMake.Film;
    const get = (filter: CreationPhotoFilter) =>
      this.creationRepository.getPhotos(owner, {
        from,
        before,
        unusedBy: ruleId,
        limit: MAX_SCANNED,
        withVideos,
        ...filter,
      });
    /** Different moments, spread over the time; for a single photo the newest. */
    const pick = (photos: CreationPhoto[]) => (count === 1 ? photos.slice(-1) : spread(oneOfEachMoment(photos), count));

    switch (recipe.when) {
      case CreationWhen.Trip: {
        return this.findTrip(search, pick);
      }
      case CreationWhen.Person: {
        const filter = { personId: recipe.personId! };
        if (recipe.make === CreationMake.ThenAndNow) {
          const [now] = await get({ ...filter, order: 'desc', limit: 1 });
          const [then] = now
            ? await get({ ...filter, from: undefined, before: this.thenBefore(now), order: 'asc', limit: 1 })
            : [];
          return then && { photos: [then, now], place: null };
        }
        return { photos: pick(await get(filter)), place: null };
      }
      case CreationWhen.Pet: {
        return { photos: pick(await get({ withPet: true })), place: null };
      }
      case CreationWhen.Favorite: {
        return { photos: pick(await get({ isFavorite: true })), place: null };
      }
      case CreationWhen.Words: {
        const embedding = await themes.resolveEmbedding(recipe.words!, recipe.words!);
        if (!embedding) {
          return;
        }
        const matches = await themes.searchByEmbedding({
          ownerId: owner.id,
          embedding,
          takenAfter: from,
          takenBefore: before,
          size: MAX_MATCHES,
          withVideos,
        });
        const ids = matches.map(({ id }) => id);
        const photos = ids.length > 0 ? await get({ ids }) : [];
        const best = photos.toSorted((left, right) => ids.indexOf(left.id) - ids.indexOf(right.id));
        return { photos: count === 1 ? best.slice(0, 1) : pick(photos), place: null };
      }
      case CreationWhen.Burst: {
        return { photos: spread(findBurst(await get({})), count), place: null };
      }
      case CreationWhen.Place: {
        return this.findPlace(search, get);
      }
    }
  }

  /** The newest trip that is over, as a spread of its photos. */
  private async findTrip(
    { owner, recipe, from, before, ruleId }: Search,
    pick: (photos: CreationPhoto[]) => CreationPhoto[],
  ): Promise<Found | undefined> {
    const home = await this.findHome(owner, from);
    if (!home) {
      return;
    }
    const clusters = await this.memoryRuleAssetRepository.getMemoryLocationClusters(owner.id, {
      takenAfter: from,
      takenBefore: before,
    });
    const trips = clusters
      .filter(
        (item) =>
          isAwayFromHome(item, home) &&
          item.assetCount >= TRIP_MIN_PHOTOS &&
          item.dayCount >= TRIP_MIN_DAYS &&
          isOver(item),
      )
      .toSorted((left, right) => right.lastDate.getTime() - left.lastDate.getTime());
    for (const { country, city } of trips) {
      const withVideos = recipe.make === CreationMake.Film;
      const place = { country: country ?? undefined, city: city ?? undefined, withVideos };
      const all = await this.creationRepository.getPhotos(owner, { from, before, limit: MAX_SCANNED, ...place });
      const unused = ruleId
        ? await this.creationRepository.getPhotos(owner, {
            from,
            before,
            limit: MAX_SCANNED,
            unusedBy: ruleId,
            ...place,
          })
        : all;
      // One suggestion for a trip: once some of its photos were used, it had its turn.
      if (all.length >= TRIP_MIN_PHOTOS && unused.length === all.length) {
        return { photos: pick(all), place: placeOf({ country, city }) };
      }
    }
  }

  /** A spot away from home photographed lately and a year or more before; for more than two photos, a city by year. */
  private async findPlace(
    { owner, recipe, from }: Search,
    get: (filter: CreationPhotoFilter) => Promise<CreationPhoto[]>,
  ): Promise<Found | undefined> {
    const home = await this.findHome(owner, from);
    const recent = await get({ hasLocation: true, order: 'desc' });
    const away = recent.filter((photo) => !home || !photo.city || photo.city !== home.city);

    if (recipe.make === CreationMake.ThenAndNow) {
      const spots = new Map<string, CreationPhoto>();
      for (const photo of away) {
        const spot = `${photo.latitude!.toFixed(2)}:${photo.longitude!.toFixed(2)}`;
        if (!spots.has(spot)) {
          spots.set(spot, photo);
        }
      }
      for (const now of spots.values().take(MAX_SPOTS)) {
        const near = { latitude: now.latitude!, longitude: now.longitude! };
        const [then] = await get({ near, from: undefined, before: this.thenBefore(now), limit: 1 });
        if (then) {
          return { photos: [then, now], place: placeOf(now) };
        }
      }
      return;
    }

    const cities = new Map(away.filter(({ city }) => city).map((photo) => [photo.city!, photo]));
    for (const [city, { country }] of cities.entries().take(MAX_SPOTS)) {
      const all = await get({ city, country: country ?? undefined, from: undefined });
      const years = oneOfEachYear(all);
      // A film has room for more than one of each year.
      const photos = recipe.make === CreationMake.Film && years.length > 1 ? oneOfEachMoment(all) : years;
      if (photos.length > 1 && photos.length >= PHOTO_COUNT[recipe.make].min) {
        return { photos: spread(photos, PHOTO_COUNT[recipe.make].max), place: city };
      }
    }
  }

  private thenBefore({ localDateTime }: CreationPhoto) {
    return DateTime.fromJSDate(localDateTime).minus({ days: THEN_DAYS }).toJSDate();
  }

  /** Where most photos of the three months before are from. */
  private async findHome(owner: CreationOwner, from: Date) {
    const clusters = await this.memoryRuleAssetRepository.getMemoryLocationClusters(owner.id, {
      takenAfter: DateTime.fromJSDate(from).minus({ days: 90 }).toJSDate(),
      takenBefore: from,
    });
    return inferHome(clusters);
  }
}
