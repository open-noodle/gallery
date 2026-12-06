import { Column, CreateDateColumn, Index, Table, Timestamp, type Generated } from '@immich/sql-tools';
import { PrimaryGeneratedUuidV7Column } from 'src/decorators.js';

// A face link removed from a space person, or moved to another one (the old key), while the person still exists
// (specs/2026-12-04-space-people-sync-design.md). Written by shared_space_person_face_delete_audit and _update_audit.
@Table('shared_space_person_face_audit')
@Index({ name: 'shared_space_person_face_audit_spaceId_id_idx', columns: ['spaceId', 'id'] })
export class SharedSpacePersonFaceAuditTable {
  @PrimaryGeneratedUuidV7Column()
  id!: Generated<string>;

  @Column({ type: 'uuid' })
  spaceId!: string;

  @Column({ type: 'uuid' })
  personId!: string;

  @Column({ type: 'uuid' })
  assetFaceId!: string;

  @CreateDateColumn({ default: () => 'clock_timestamp()', index: true })
  deletedAt!: Generated<Timestamp>;
}
