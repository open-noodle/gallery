import { MemoryType } from 'src/enum.js';
import * as backInTheDay from 'src/gallery/services/memory-rules/back-in-the-day.rule.js';
import { OVER_YEARS_CAP } from 'src/gallery/services/memory-rules/curation.util.js';
import * as favoritesThrowback from 'src/gallery/services/memory-rules/favorites-throwback.rule.js';
import {
  MEMORY_TYPE_KEYS,
  MEMORY_TYPE_METADATA,
  buildDefaultMemoryTypeMap,
  getAdminAvailableMemoryTypeKeys,
  getMemoryTypeFloor,
  getMemoryTypeKeyForMemory,
  getMemoryTypeMetadata,
  isMemoryTypeEnabledForUser,
} from 'src/gallery/services/memory-rules/memory-type.metadata.js';
import * as monthRecap from 'src/gallery/services/memory-rules/month-recap.rule.js';
import * as onThisDayPlace from 'src/gallery/services/memory-rules/on-this-day-place.rule.js';
import * as peopleTogether from 'src/gallery/services/memory-rules/people-together.rule.js';
import * as personOverYears from 'src/gallery/services/memory-rules/person-over-years.rule.js';
import * as personThrowback from 'src/gallery/services/memory-rules/person-throwback.rule.js';
import * as placeOverYears from 'src/gallery/services/memory-rules/place-over-years.rule.js';
import * as randomDay from 'src/gallery/services/memory-rules/random-day.rule.js';
import * as randomPlace from 'src/gallery/services/memory-rules/random-place.rule.js';
import * as recentTrip from 'src/gallery/services/memory-rules/recent-trip.rule.js';
import * as seasonRecap from 'src/gallery/services/memory-rules/season-recap.rule.js';
import * as themed from 'src/gallery/services/memory-rules/themed.rule.js';
import * as tripAnniversary from 'src/gallery/services/memory-rules/trip-anniversary.rule.js';
import { curateTripAssets } from 'src/gallery/services/memory-rules/trip.util.js';
import * as videoMoments from 'src/gallery/services/memory-rules/video-moments.rule.js';

/**
The smallest asset count each rule can actually emit. This is NOT always its pool gate:
the trip rules burst-collapse before sampling, so a 7-asset trip can emit 2. See spec §6.4.
*/
const SMALLEST_EMITTED_SAMPLE: Record<string, number> = {
  on_this_day: 1, // no gate at all — the defect in spec §2.3
  recent_trip: 2, // burst-collapsed, see the dedicated test below
  month_recap: monthRecap.MIN_ASSETS,
  favorites_throwback: favoritesThrowback.MIN_FAVORITES,
  on_this_day_place: onThisDayPlace.MIN_ASSETS,
  season_recap: seasonRecap.MIN_ASSETS,
  people_together: peopleTogether.MIN_ASSETS,
  video_moments: videoMoments.MIN_ASSETS,
  trip_anniversary: 2, // same burst-collapse as recent_trip
  themed: themed.MIN_ASSETS,
  person_throwback: personThrowback.MIN_CHAPTER_ASSETS,
  person_over_years: personOverYears.MIN_ASSETS,
  place_over_years: placeOverYears.MIN_YEARS * placeOverYears.MIN_ASSETS_PER_YEAR,
  back_in_the_day: backInTheDay.MIN_ASSETS,
  random_day: randomDay.MIN_ASSETS,
  random_place: randomPlace.MIN_ASSETS,
};

/** Fixture helper: an asset at `day 2025-09-<day>` at the given minute past 12:00 UTC. */
const burst = (day: number, minute: number) => ({
  id: `${day}-${minute}`,
  localDateTime: new Date(Date.UTC(2025, 8, day, 12, minute)),
});

describe('memory-type.metadata', () => {
  describe('MEMORY_TYPE_METADATA', () => {
    it('has unique keys', () => {
      const keys = MEMORY_TYPE_METADATA.map((m) => m.key);
      expect(new Set(keys).size).toBe(keys.length);
    });

    it('contains the current types with expected attributes', () => {
      expect(MEMORY_TYPE_METADATA).toEqual([
        { key: 'on_this_day', kind: 'on_this_day', defaultEnabled: true, adminConfigurable: true, minAssets: 3 },
        { key: 'recent_trip', kind: 'rule', defaultEnabled: true, adminConfigurable: true, minAssets: 2 },
        { key: 'month_recap', kind: 'rule', defaultEnabled: true, adminConfigurable: true, minAssets: 8 },
        { key: 'favorites_throwback', kind: 'rule', defaultEnabled: true, adminConfigurable: true, minAssets: 3 },
        { key: 'on_this_day_place', kind: 'rule', defaultEnabled: true, adminConfigurable: true, minAssets: 3 },
        { key: 'season_recap', kind: 'rule', defaultEnabled: true, adminConfigurable: true, minAssets: 10 },
        { key: 'people_together', kind: 'rule', defaultEnabled: true, adminConfigurable: true, minAssets: 4 },
        { key: 'video_moments', kind: 'rule', defaultEnabled: true, adminConfigurable: true, minAssets: 3 },
        { key: 'trip_anniversary', kind: 'rule', defaultEnabled: true, adminConfigurable: true, minAssets: 2 },
        { key: 'themed', kind: 'rule', defaultEnabled: true, adminConfigurable: true, minAssets: 5 },
        { key: 'person_throwback', kind: 'rule', defaultEnabled: true, adminConfigurable: true, minAssets: 4 },
        { key: 'person_over_years', kind: 'rule', defaultEnabled: true, adminConfigurable: true, minAssets: 6 },
        { key: 'place_over_years', kind: 'rule', defaultEnabled: true, adminConfigurable: true, minAssets: 6 },
        { key: 'back_in_the_day', kind: 'rule', defaultEnabled: true, adminConfigurable: true, minAssets: 5 },
        { key: 'random_day', kind: 'rule', defaultEnabled: true, adminConfigurable: true, minAssets: 4 },
        { key: 'random_place', kind: 'rule', defaultEnabled: true, adminConfigurable: true, minAssets: 4 },
      ]);
    });

    it('every rule-kind entry has a non-empty key', () => {
      const ruleEntries = MEMORY_TYPE_METADATA.filter((m) => m.kind === 'rule');
      for (const meta of ruleEntries) {
        expect(typeof meta.key).toBe('string');
        expect(meta.key.length).toBeGreaterThan(0);
      }
    });

    it('MEMORY_TYPE_KEYS lists keys in registry order', () => {
      expect(MEMORY_TYPE_KEYS).toEqual([
        'on_this_day',
        'recent_trip',
        'month_recap',
        'favorites_throwback',
        'on_this_day_place',
        'season_recap',
        'people_together',
        'video_moments',
        'trip_anniversary',
        'themed',
        'person_throwback',
        'person_over_years',
        'place_over_years',
        'back_in_the_day',
        'random_day',
        'random_place',
      ]);
    });
  });

  describe('buildDefaultMemoryTypeMap', () => {
    it('returns all keys enabled', () => {
      expect(buildDefaultMemoryTypeMap()).toEqual({
        on_this_day: true,
        recent_trip: true,
        month_recap: true,
        favorites_throwback: true,
        on_this_day_place: true,
        season_recap: true,
        people_together: true,
        video_moments: true,
        trip_anniversary: true,
        themed: true,
        person_throwback: true,
        person_over_years: true,
        place_over_years: true,
        back_in_the_day: true,
        random_day: true,
        random_place: true,
      });
    });
  });

  describe('getMemoryTypeMetadata', () => {
    it('returns the entry for a known key', () => {
      expect(getMemoryTypeMetadata('recent_trip')?.kind).toBe('rule');
    });

    it('returns undefined for an unknown key', () => {
      expect(getMemoryTypeMetadata('nope')).toBeUndefined();
    });

    // OD-3: birthday memories are upstream's MemoryType.Birthday, with no Gallery toggle.
    it('has no birthday entry', () => {
      expect(getMemoryTypeMetadata('birthday')).toBeUndefined();
    });
  });

  describe('getMemoryTypeKeyForMemory', () => {
    it('maps OnThisDay to on_this_day', () => {
      expect(getMemoryTypeKeyForMemory(MemoryType.OnThisDay, { year: 2020 })).toBe('on_this_day');
    });

    it('maps Rule to its ruleId', () => {
      expect(getMemoryTypeKeyForMemory(MemoryType.Rule, { ruleId: 'recent_trip' })).toBe('recent_trip');
    });

    it('maps Rule to people_together', () => {
      expect(getMemoryTypeKeyForMemory(MemoryType.Rule, { ruleId: 'people_together' })).toBe('people_together');
    });

    it('returns undefined for Rule without a string ruleId', () => {
      expect(getMemoryTypeKeyForMemory(MemoryType.Rule, {})).toBeUndefined();
      expect(getMemoryTypeKeyForMemory(MemoryType.Rule, null)).toBeUndefined();
      expect(getMemoryTypeKeyForMemory(MemoryType.Rule, { ruleId: 42 })).toBeUndefined();
    });
  });

  describe('getAdminAvailableMemoryTypeKeys', () => {
    it('returns all types when no overrides', () => {
      expect(getAdminAvailableMemoryTypeKeys({})).toEqual(
        new Set([
          'on_this_day',
          'recent_trip',
          'month_recap',
          'favorites_throwback',
          'on_this_day_place',
          'season_recap',
          'people_together',
          'video_moments',
          'trip_anniversary',
          'themed',
          'person_throwback',
          'person_over_years',
          'place_over_years',
          'back_in_the_day',
          'random_day',
          'random_place',
        ]),
      );
    });

    it('adds month_recap as a rule type mapping to its ruleId', () => {
      expect(getMemoryTypeKeyForMemory(MemoryType.Rule, { ruleId: 'month_recap' })).toBe('month_recap');
      expect(getMemoryTypeMetadata('month_recap')).toEqual({
        key: 'month_recap',
        kind: 'rule',
        defaultEnabled: true,
        adminConfigurable: true,
        minAssets: 8,
      });
    });

    it('honors an explicit types override', () => {
      const result = getAdminAvailableMemoryTypeKeys({ types: { recent_trip: false } });
      expect(result.has('recent_trip')).toBe(false);
      expect(result.has('month_recap')).toBe(true);
      expect(result.has('on_this_day')).toBe(true);
    });

    it('honors a legacy bool when there is no types override', () => {
      const result = getAdminAvailableMemoryTypeKeys({ recentTrips: false });
      expect(result.has('recent_trip')).toBe(false);
      expect(result.has('month_recap')).toBe(true);
    });

    it('prefers an explicit types value over the legacy bool', () => {
      const result = getAdminAvailableMemoryTypeKeys({ recentTrips: false, types: { recent_trip: true } });
      expect(result.has('recent_trip')).toBe(true);
    });

    it('ignores unknown keys in the types map', () => {
      expect(getAdminAvailableMemoryTypeKeys({ types: { unknown_key: true } })).toEqual(
        new Set([
          'on_this_day',
          'recent_trip',
          'month_recap',
          'favorites_throwback',
          'on_this_day_place',
          'season_recap',
          'people_together',
          'video_moments',
          'trip_anniversary',
          'themed',
          'person_throwback',
          'person_over_years',
          'place_over_years',
          'back_in_the_day',
          'random_day',
          'random_place',
        ]),
      );
    });
  });

  describe('isMemoryTypeEnabledForUser', () => {
    it('defaults to enabled for a known key', () => {
      expect(isMemoryTypeEnabledForUser(undefined, 'month_recap')).toBe(true);
    });

    it('defaults to enabled for people_together', () => {
      expect(isMemoryTypeEnabledForUser(undefined, 'people_together')).toBe(true);
    });

    it('honors an explicit override', () => {
      expect(isMemoryTypeEnabledForUser({ month_recap: false }, 'month_recap')).toBe(false);
    });

    it('falls back to the default when the key is absent from the map', () => {
      expect(isMemoryTypeEnabledForUser({}, 'recent_trip')).toBe(true);
    });

    it('returns false for an unknown key', () => {
      expect(isMemoryTypeEnabledForUser(undefined, 'unknown_key')).toBe(false);
    });
  });

  describe('minAssets floors', () => {
    it('declares a positive integer floor for every registry key', () => {
      for (const meta of MEMORY_TYPE_METADATA) {
        expect(Number.isSafeInteger(meta.minAssets), `${meta.key} minAssets must be an integer`).toBe(true);
        expect(meta.minAssets, `${meta.key} minAssets must be positive`).toBeGreaterThan(0);
      }
    });

    it('covers every registry key in SMALLEST_EMITTED_SAMPLE — a new rule without a floor fails here', () => {
      expect(Object.keys(SMALLEST_EMITTED_SAMPLE).toSorted()).toEqual([...MEMORY_TYPE_KEYS].toSorted());
    });

    it('never sets a floor above what the rule can emit, except on_this_day', () => {
      for (const meta of MEMORY_TYPE_METADATA) {
        if (meta.key === 'on_this_day') {
          continue;
        }
        expect(meta.minAssets, `${meta.key} floor exceeds its smallest emitted sample`).toBeLessThanOrEqual(
          SMALLEST_EMITTED_SAMPLE[meta.key]!,
        );
      }
    });

    it('never sets a floor above the rule cap that bounds the sample', () => {
      const caps: Record<string, number> = {
        recent_trip: recentTrip.ASSET_CAP,
        month_recap: monthRecap.ASSET_CAP,
        favorites_throwback: favoritesThrowback.ASSET_CAP,
        on_this_day_place: onThisDayPlace.ASSET_CAP,
        season_recap: seasonRecap.ASSET_CAP,
        people_together: peopleTogether.ASSET_CAP,
        video_moments: videoMoments.ASSET_CAP,
        trip_anniversary: tripAnniversary.ASSET_CAP,
        themed: themed.ASSET_CAP,
        person_throwback: personThrowback.ASSET_CAP,
        person_over_years: OVER_YEARS_CAP,
        place_over_years: OVER_YEARS_CAP,
        back_in_the_day: backInTheDay.ASSET_CAP,
        random_day: randomDay.ASSET_CAP,
        random_place: randomPlace.ASSET_CAP,
      };

      for (const [key, cap] of Object.entries(caps)) {
        expect(getMemoryTypeFloor(key), `${key} floor exceeds its ASSET_CAP`).toBeLessThanOrEqual(cap);
      }
    });

    it('sets on_this_day deliberately above what it can emit — that is the point (spec §2.3)', () => {
      expect(getMemoryTypeFloor('on_this_day')).toBeGreaterThan(SMALLEST_EMITTED_SAMPLE.on_this_day!);
    });

    it('keeps trip floors under what burst collapse can produce', () => {
      // Seven assets in two tight bursts on two days collapse to two representatives.
      const assets = [burst(1, 0), burst(1, 1), burst(1, 2), burst(1, 3), burst(2, 0), burst(2, 1), burst(2, 2)];

      const curated = curateTripAssets(assets, 10);

      expect(curated.length).toBeLessThanOrEqual(SMALLEST_EMITTED_SAMPLE.recent_trip!);
      expect(getMemoryTypeFloor('recent_trip')).toBeLessThanOrEqual(curated.length);
      expect(getMemoryTypeFloor('trip_anniversary')).toBeLessThanOrEqual(curated.length);
    });

    it('returns 0 for an unknown key so it is never removed for size', () => {
      expect(getMemoryTypeFloor('not_a_rule')).toBe(0);
      expect(getMemoryTypeFloor(undefined)).toBe(0);
    });
  });
});
