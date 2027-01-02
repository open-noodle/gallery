import { Injectable } from '@nestjs/common';
import { Kysely, sql } from 'kysely';
import { InjectKysely } from 'nestjs-kysely';
import { AssetVisibility } from 'src/enum.js';
import { personIsPet } from 'src/gallery/utils/person-sidecar.js';
import { touchTagAssets } from 'src/gallery/utils/tag-membership.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { DB } from 'src/schema/index.js';
import { anyUuid } from 'src/utils/database.js';

export interface ClassificationFaceSummary {
  hasAssignedFace: boolean;
  hasNamedPerson: boolean;
  hasNamedVisiblePerson: boolean;
}

@Injectable()
export class ClassificationRepository {
  constructor(
    @InjectKysely() private db: Kysely<DB>,
    private logger: LoggingRepository,
  ) {
    this.logger.setContext(ClassificationRepository.name);
  }

  async removeAutoTagAssignments(categoryName: string) {
    const tagValue = `Auto/${categoryName}`;

    await this.db.transaction().execute(async (tx) => {
      const tags = await tx.selectFrom('tag').select('id').where('value', '=', tagValue).execute();
      if (tags.length === 0) {
        return;
      }

      const removed = await tx
        .deleteFrom('tag_asset')
        .where('tagId', '=', anyUuid(tags.map((tag) => tag.id)))
        .returningAll()
        .execute();
      const assetIds = [...new Set(removed.map(({ assetId }) => assetId))];

      if (assetIds.length > 0) {
        await tx
          .updateTable('asset')
          .set({ visibility: AssetVisibility.Timeline })
          .where('id', '=', anyUuid(assetIds))
          .where('visibility', '=', AssetVisibility.Archive)
          .execute();
        await touchTagAssets(tx, removed);
      }
    });
  }

  async resetClassifiedAt() {
    await this.db
      .updateTable('asset_job_status_gallery')
      .set({ classifiedAt: null })
      .where('classifiedAt', 'is not', null)
      .execute();
  }

  async setClassifiedAt(assetId: string) {
    const classifiedAt = new Date().toISOString();
    await this.db
      .insertInto('asset_job_status_gallery')
      .columns(['assetId', 'classifiedAt'])
      // insert-select: an asset deleted mid-job inserts nothing instead of failing the FK
      .expression((eb) =>
        eb
          .selectFrom('asset')
          .select((s) => [s.ref('asset.id').as('assetId'), s.val(classifiedAt).as('classifiedAt')])
          .where('asset.id', '=', assetId),
      )
      .onConflict((oc) => oc.column('assetId').doUpdateSet({ classifiedAt }))
      .execute();
  }

  async getFaceSummary(assetId: string): Promise<ClassificationFaceSummary> {
    const row = await this.db
      .selectFrom('asset_face')
      .innerJoin('person', 'person.personGroupId', 'asset_face.personGroupId')
      .select([
        sql<boolean>`count(*) > 0`.as('hasAssignedFace'),
        sql<boolean>`count(*) filter (where btrim("person"."name") != '') > 0`.as('hasNamedPerson'),
        sql<boolean>`count(*) filter (where btrim("person"."name") != '' and "person"."isHidden" is false) > 0`.as(
          'hasNamedVisiblePerson',
        ),
      ])
      .where('asset_face.assetId', '=', assetId)
      .where('asset_face.deletedAt', 'is', null)
      .where('asset_face.isVisible', 'is', true)
      .where('asset_face.personGroupId', 'is not', null)
      .where((eb) => eb.not(personIsPet()))
      .executeTakeFirst();

    return {
      hasAssignedFace: row?.hasAssignedFace ?? false,
      hasNamedPerson: row?.hasNamedPerson ?? false,
      hasNamedVisiblePerson: row?.hasNamedVisiblePerson ?? false,
    };
  }

  streamUnclassifiedAssets() {
    return this.db
      .selectFrom('asset_job_status as ajs')
      .innerJoin('asset as a', 'a.id', 'ajs.assetId')
      .innerJoin('smart_search as ss', 'ss.assetId', 'a.id')
      .leftJoin('asset_job_status_gallery as ajsg', 'ajsg.assetId', 'a.id')
      .select(['a.id', 'a.ownerId'])
      .where('ajsg.classifiedAt', 'is', null)
      .stream();
  }
}
