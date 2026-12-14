import { Injectable } from '@nestjs/common';
import { Kysely, sql } from 'kysely';
import { InjectKysely } from 'nestjs-kysely';
import {
  CreateSavedLocationDto,
  type SavedLocationEntity,
  UpdateSavedLocationDto,
} from 'src/gallery/dtos/saved-location.dto.js';
import { DB } from 'src/schema/index.js';

@Injectable()
export class SavedLocationRepository {
  constructor(@InjectKysely() private db: Kysely<DB>) {}

  async create(userId: string, dto: CreateSavedLocationDto): Promise<SavedLocationEntity> {
    return this.db
      .insertInto('saved_location')
      .values({
        userId,
        name: dto.name,
        label: dto.label,
        description: dto.description ?? null,
        latitude: dto.latitude,
        longitude: dto.longitude,
        radius: dto.radius ?? 50,
        isFavorite: false,
        icon: dto.icon ?? null,
      })
      .returningAll()
      .executeTakeFirstOrThrow();
  }

  async getAll(userId: string): Promise<SavedLocationEntity[]> {
    return this.db
      .selectFrom('saved_location')
      .selectAll()
      .where('userId', '=', userId)
      .orderBy('isFavorite', 'desc')
      .orderBy('label', 'asc')
      .execute();
  }

  async getById(id: string, userId: string): Promise<SavedLocationEntity | null> {
    const res = await this.db
      .selectFrom('saved_location')
      .selectAll()
      .where('id', '=', id)
      .where('userId', '=', userId)
      .executeTakeFirst();
    return res ?? null;
  }

  async update(id: string, userId: string, dto: UpdateSavedLocationDto): Promise<SavedLocationEntity> {
    return this.db
      .updateTable('saved_location')
      .set({
        name: dto.name,
        label: dto.label,
        description: dto.description !== undefined ? dto.description : undefined,
        latitude: dto.latitude,
        longitude: dto.longitude,
        radius: dto.radius,
        isFavorite: dto.isFavorite,
        icon: dto.icon !== undefined ? dto.icon : undefined,
        updatedAt: sql`now()`,
      })
      .where('id', '=', id)
      .where('userId', '=', userId)
      .returningAll()
      .executeTakeFirstOrThrow();
  }

  async delete(id: string, userId: string): Promise<void> {
    await this.db.deleteFrom('saved_location').where('id', '=', id).where('userId', '=', userId).execute();
  }

  async findDuplicateLocation(
    userId: string,
    latitude: number,
    longitude: number,
    excludeId?: string,
  ): Promise<SavedLocationEntity | null> {
    const threshold = 0.0001; // ~11 meters tolerance
    let query = this.db
      .selectFrom('saved_location')
      .selectAll()
      .where('userId', '=', userId)
      .where(sql`abs(latitude - ${latitude})`, '<', threshold)
      .where(sql`abs(longitude - ${longitude})`, '<', threshold);

    if (excludeId) {
      query = query.where('id', '!=', excludeId);
    }

    const res = await query.executeTakeFirst();
    return res ?? null;
  }

  async findByLabel(userId: string, label: string, excludeId?: string): Promise<SavedLocationEntity | null> {
    let query = this.db
      .selectFrom('saved_location')
      .selectAll()
      .where('userId', '=', userId)
      .where(sql`lower(trim(label))`, '=', label.trim().toLowerCase());

    if (excludeId) {
      query = query.where('id', '!=', excludeId);
    }

    const res = await query.executeTakeFirst();
    return res ?? null;
  }

  async findByProximity(userId: string, latitude: number, longitude: number): Promise<SavedLocationEntity[]> {
    return this.db
      .selectFrom('saved_location')
      .selectAll()
      .where('userId', '=', userId)
      .where(
        sql`earth_box(ll_to_earth_public(saved_location.latitude, saved_location.longitude), saved_location.radius)`,
        '@>',
        sql`ll_to_earth_public(${latitude}, ${longitude})`,
      )
      .where(
        sql`earth_distance(ll_to_earth_public(saved_location.latitude, saved_location.longitude), ll_to_earth_public(${latitude}, ${longitude}))`,
        '<=',
        sql`saved_location.radius`,
      )
      .orderBy('isFavorite', 'desc')
      .orderBy('label', 'asc')
      .execute();
  }
}
