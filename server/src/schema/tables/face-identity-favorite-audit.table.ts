import { Column, CreateDateColumn, Index, Table, Timestamp, type Generated } from '@immich/sql-tools';
import { PrimaryGeneratedUuidV7Column } from 'src/decorators.js';

// A face_identity_favorite row removed, or rewritten to another identity (the old key)
// (specs/2026-12-04-space-people-sync-design.md).
@Table('face_identity_favorite_audit')
@Index({ name: 'face_identity_favorite_audit_userId_id_idx', columns: ['userId', 'id'] })
export class FaceIdentityFavoriteAuditTable {
  @PrimaryGeneratedUuidV7Column()
  id!: Generated<string>;

  @Column({ type: 'uuid' })
  userId!: string;

  @Column({ type: 'uuid' })
  identityId!: string;

  @CreateDateColumn({ default: () => 'clock_timestamp()', index: true })
  deletedAt!: Generated<Timestamp>;
}
