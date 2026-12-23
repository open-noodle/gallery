import { Injectable } from '@nestjs/common';
import { sql, type ExpressionBuilder, type Kysely } from 'kysely';
import { InjectKysely } from 'nestjs-kysely';
import { DummyValue, GenerateSql } from 'src/decorators.js';
import { AssetFileType, AssetType, AssetVisibility } from 'src/enum.js';
import { projectedDuration } from 'src/gallery/utils/projected-duration.js';
import { DB } from 'src/schema/index.js';
import { favoriteExistsFor } from 'src/utils/favorite.js';

/** Photos taken from `from` (inclusive) to `before` (exclusive), in the photo's own local time. */
export interface RecapRange {
  from: Date;
  before: Date;
}

export interface RecapDay {
  /** YYYY-MM-DD */
  day: string;
  count: number;
}

export interface RecapDayPlace extends RecapDay {
  country: string | null;
  city: string | null;
  latitude: number;
  longitude: number;
}

export interface RecapPersonRow {
  id: string;
  name: string;
  isPet: boolean;
  count: number;
  days: number;
  /** The first day this person was ever photographed, also outside the range. */
  firstDay: string;
}

export interface RecapPickFilter {
  /** Only this day, YYYY-MM-DD. */
  day?: string;
  country?: string | null;
  city?: string | null;
  /** Everyone here is in the photo. */
  personIds?: string[];
}

export interface RecapAssetRow {
  id: string;
  type: AssetType;
  localDateTime: Date;
  thumbhash: Buffer | null;
}

const localDay = sql<string>`to_char(asset."localDateTime" at time zone 'UTC', 'YYYY-MM-DD')`;

// What a camera or a scanner writes when it has no clock. Nobody's first photo ever.
const NO_CLOCK_DAYS = ['1904-01-01', '1970-01-01'];

const range: RecapRange = { from: DummyValue.DATE, before: DummyValue.DATE };

/**
Counts behind the recaps. Every query reads the owner's own timeline: nothing archived, locked, hidden or in the
trash, and nothing shared by others, so a recap never says more than the Photos page already shows.
*/
@Injectable()
export class RecapRepository {
  constructor(@InjectKysely() private db: Kysely<DB>) {}

  /** Every day with a photo or video, oldest first. */
  @GenerateSql({ params: [DummyValue.UUID, range] })
  getDays(ownerId: string, range: RecapRange): Promise<RecapDay[]> {
    return this.counted(ownerId, range)
      .select(localDay.as('day'))
      .select((eb) => eb.fn.countAll<number>().$castTo<number>().as('count'))
      .groupBy(localDay)
      .orderBy('day', 'asc')
      .execute();
  }

  /** Where each day was spent: one row per day and city, oldest first, the most photographed city of a day first. */
  @GenerateSql({ params: [DummyValue.UUID, range] })
  getDayPlaces(ownerId: string, range: RecapRange): Promise<RecapDayPlace[]> {
    return this.counted(ownerId, range)
      .innerJoin('asset_exif', 'asset_exif.assetId', 'asset.id')
      .select(localDay.as('day'))
      .select(['asset_exif.country', 'asset_exif.city'])
      .select((eb) => [
        eb.fn.countAll<number>().$castTo<number>().as('count'),
        eb.fn.avg<number>('asset_exif.latitude').$castTo<number>().as('latitude'),
        eb.fn.avg<number>('asset_exif.longitude').$castTo<number>().as('longitude'),
      ])
      .where('asset_exif.latitude', 'is not', null)
      .where('asset_exif.longitude', 'is not', null)
      .groupBy([localDay, 'asset_exif.country', 'asset_exif.city'])
      .orderBy('day', 'asc')
      .orderBy('count', 'desc')
      .orderBy('asset_exif.city', 'asc')
      .execute();
  }

  @GenerateSql({ params: [DummyValue.UUID, range] })
  getHours(ownerId: string, range: RecapRange) {
    const hour = sql<number>`extract(hour from asset."localDateTime" at time zone 'UTC')::int`;
    return this.counted(ownerId, range)
      .select(hour.as('hour'))
      .select((eb) => eb.fn.countAll<number>().$castTo<number>().as('count'))
      .groupBy(hour)
      .execute();
  }

  @GenerateSql({ params: [DummyValue.UUID, range] })
  getCameras(ownerId: string, range: RecapRange) {
    return this.counted(ownerId, range)
      .innerJoin('asset_exif', 'asset_exif.assetId', 'asset.id')
      .select(['asset_exif.make', 'asset_exif.model'])
      .select((eb) => eb.fn.countAll<number>().$castTo<number>().as('count'))
      .where('asset_exif.model', 'is not', null)
      .where('asset_exif.model', '!=', '')
      .groupBy(['asset_exif.make', 'asset_exif.model'])
      .orderBy('count', 'desc')
      .orderBy('asset_exif.model', 'asc')
      .execute();
  }

  @GenerateSql({ params: [DummyValue.UUID, range] })
  getVideos(ownerId: string, range: RecapRange) {
    return this.db
      .selectFrom(
        this.counted(ownerId, range)
          .select((eb) => projectedDuration(eb))
          .where('asset.type', '=', AssetType.Video)
          .as('video'),
      )
      .select((eb) => [
        eb.fn.countAll<number>().$castTo<number>().as('count'),
        // milliseconds; double precision, because a big library passes 2^31
        sql<number>`coalesce(sum(video.duration), 0)::double precision`.as('duration'),
      ])
      .executeTakeFirstOrThrow();
  }

  /** Named, not hidden people and pets in the range, the most photographed first. */
  @GenerateSql({ params: [DummyValue.UUID, range] })
  getPeople(ownerId: string, { from, before }: RecapRange): Promise<RecapPersonRow[]> {
    const inRange = sql`asset."localDateTime" >= ${from}`;
    const count = sql<number>`(count(distinct asset.id) filter (where ${inRange}))::int`;
    return this.counted(ownerId, { from: new Date(-8_640_000_000_000), before })
      .innerJoin('asset_face', 'asset_face.assetId', 'asset.id')
      .innerJoin('person', 'person.personGroupId', 'asset_face.personGroupId')
      .leftJoin('person_pet', 'person_pet.personGroupId', 'person.personGroupId')
      .select(['person.personGroupId as id', 'person.name'])
      .select(sql<boolean>`person_pet."personGroupId" is not null`.as('isPet'))
      .select(count.as('count'))
      .select(sql<number>`(count(distinct ${localDay}) filter (where ${inRange}))::int`.as('days'))
      .select(sql<string>`min(${localDay})`.as('firstDay'))
      .where((eb) => this.knownFace(eb, ownerId))
      .groupBy(['person.personGroupId', 'person.name', 'person_pet.personGroupId'])
      .having(count, '>', 0)
      .orderBy('count', 'desc')
      .orderBy('person.name', 'asc')
      .orderBy('person.personGroupId', 'asc')
      .execute();
  }

  /** The two named people in the most photos together. */
  @GenerateSql({ params: [DummyValue.UUID, range] })
  getPair(ownerId: string, range: RecapRange) {
    return this.db
      .with('appearance', () =>
        this.counted(ownerId, range)
          .innerJoin('asset_face', 'asset_face.assetId', 'asset.id')
          .innerJoin('person', 'person.personGroupId', 'asset_face.personGroupId')
          .select(['asset.id as assetId', 'person.personGroupId as personId'])
          .where((eb) => this.knownFace(eb, ownerId))
          .distinct(),
      )
      .selectFrom('appearance as first')
      .innerJoin('appearance as second', (join) =>
        join.onRef('first.assetId', '=', 'second.assetId').onRef('first.personId', '<', 'second.personId'),
      )
      .select(['first.personId as firstId', 'second.personId as secondId'])
      .select((eb) => eb.fn.countAll<number>().$castTo<number>().as('count'))
      .groupBy(['first.personId', 'second.personId'])
      .orderBy('count', 'desc')
      .orderBy('first.personId', 'asc')
      .orderBy('second.personId', 'asc')
      .limit(1)
      .executeTakeFirst();
  }

  /** The photo with the most faces, named or not. Pets do not count. */
  @GenerateSql({ params: [DummyValue.UUID, range] })
  getBiggestGroup(ownerId: string, range: RecapRange) {
    return this.pickable(ownerId, range)
      .innerJoin('asset_face', 'asset_face.assetId', 'asset.id')
      .leftJoin('person_pet', 'person_pet.personGroupId', 'asset_face.personGroupId')
      .select((eb) => eb.fn.countAll<number>().$castTo<number>().as('people'))
      .where('asset.type', '=', AssetType.Image)
      .where('asset_face.deletedAt', 'is', null)
      .where('asset_face.isVisible', '=', true)
      .where('person_pet.personGroupId', 'is', null)
      .groupBy('asset.id')
      .orderBy('people', 'desc')
      .orderBy('asset.localDateTime', 'asc')
      .orderBy('asset.id', 'asc')
      .limit(1)
      .executeTakeFirst();
  }

  /** The nth photos of the whole library, counted in the order they were taken. */
  @GenerateSql({ params: [DummyValue.UUID, DummyValue.DATE, [1000]] })
  getMilestones(ownerId: string, before: Date, numbers: number[]) {
    return this.db
      .with('numbered', () =>
        this.counted(ownerId, { from: new Date(-8_640_000_000_000), before })
          .select('asset.id')
          .select(sql<number>`(row_number() over (order by asset."localDateTime", asset.id))::int`.as('number')),
      )
      .selectFrom('numbered')
      .innerJoin('asset', 'asset.id', 'numbered.id')
      .select(['numbered.number', 'asset.id', 'asset.type', 'asset.localDateTime', 'asset.thumbhash'])
      .where('numbered.number', 'in', numbers)
      .orderBy('numbered.number', 'asc')
      .execute();
  }

  /** The best photo of every month or year: a favourite if there is one, else one a camera took. */
  @GenerateSql({ params: [DummyValue.UUID, range, 'month'] })
  getPicks(ownerId: string, range: RecapRange, per: 'month' | 'year') {
    const period = sql<number>`extract(${sql.raw(per)} from asset."localDateTime" at time zone 'UTC')::int`;
    return this.pickable(ownerId, range)
      .leftJoin('asset_exif', 'asset_exif.assetId', 'asset.id')
      .distinctOn(period)
      .select(period.as('period'))
      .orderBy(period)
      .orderBy((eb) => favoriteExistsFor(eb as unknown as ExpressionBuilder<DB, keyof DB>, ownerId), 'desc')
      .orderBy(sql`asset_exif.model is not null`, 'desc')
      .orderBy(sql`asset.type = ${sql.lit(AssetType.Image)}`, 'desc')
      .orderBy(sql`md5(asset.id::text)`)
      .execute();
  }

  /** The best photo of one day, place or group of people, by the same order as `getPicks`. */
  @GenerateSql(
    { name: 'day', params: [DummyValue.UUID, range, { day: DummyValue.STRING }] },
    { name: 'place', params: [DummyValue.UUID, range, { country: DummyValue.STRING, city: DummyValue.STRING }] },
    { name: 'people', params: [DummyValue.UUID, range, { personIds: [DummyValue.UUID] }] },
  )
  getPick(ownerId: string, range: RecapRange, { day, country, city, personIds }: RecapPickFilter) {
    return this.pickable(ownerId, range)
      .leftJoin('asset_exif', 'asset_exif.assetId', 'asset.id')
      .$if(day !== undefined, (qb) => qb.where(localDay, '=', day!))
      .$if(country !== undefined, (qb) => qb.where('asset_exif.country', 'is not distinct from', country!))
      .$if(city !== undefined, (qb) => qb.where('asset_exif.city', 'is not distinct from', city!))
      .$if(!!personIds, (qb) =>
        qb.where((eb) =>
          eb.and(
            personIds!.map((personId) =>
              eb.exists(
                eb
                  .selectFrom('asset_face')
                  .select('asset_face.id')
                  .whereRef('asset_face.assetId', '=', 'asset.id')
                  .where('asset_face.personGroupId', '=', personId)
                  .where('asset_face.deletedAt', 'is', null)
                  .where('asset_face.isVisible', '=', true),
              ),
            ),
          ),
        ),
      )
      .orderBy((eb) => favoriteExistsFor(eb as unknown as ExpressionBuilder<DB, keyof DB>, ownerId), 'desc')
      .orderBy(sql`asset_exif.model is not null`, 'desc')
      .orderBy(sql`asset.type = ${sql.lit(AssetType.Image)}`, 'desc')
      .orderBy(sql`md5(asset.id::text)`)
      .limit(1)
      .executeTakeFirst();
  }

  /** The first or last photo of the range. */
  @GenerateSql({ params: [DummyValue.UUID, range, 'asc'] })
  getEnd(ownerId: string, range: RecapRange, order: 'asc' | 'desc') {
    return this.pickable(ownerId, range)
      .orderBy('asset.localDateTime', order)
      .orderBy('asset.id', order)
      .limit(1)
      .executeTakeFirst();
  }

  private counted(ownerId: string, { from, before }: RecapRange) {
    return this.db
      .selectFrom('asset')
      .where('asset.ownerId', '=', ownerId)
      .where('asset.visibility', '=', AssetVisibility.Timeline)
      .where('asset.deletedAt', 'is', null)
      .where('asset.localDateTime', '>=', from)
      .where('asset.localDateTime', '<', before)
      .where(localDay, 'not in', NO_CLOCK_DAYS);
  }

  /** Photos a page can show: they have a preview. */
  private pickable(ownerId: string, range: RecapRange) {
    return this.counted(ownerId, range)
      .select(['asset.id', 'asset.type', 'asset.localDateTime', 'asset.thumbhash'])
      .where((eb) =>
        eb.exists(
          eb
            .selectFrom('asset_file')
            .select('asset_file.assetId')
            .whereRef('asset_file.assetId', '=', 'asset.id')
            .where('asset_file.type', '=', AssetFileType.Preview),
        ),
      );
  }

  private knownFace(eb: ExpressionBuilder<DB, 'asset_face' | 'person'>, ownerId: string) {
    return eb.and([
      eb('asset_face.deletedAt', 'is', null),
      eb('asset_face.isVisible', '=', true),
      eb('person.ownerId', '=', ownerId),
      eb('person.isHidden', '=', false),
      eb('person.name', '!=', ''),
    ]);
  }
}
