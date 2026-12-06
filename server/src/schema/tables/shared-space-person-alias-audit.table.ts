import { Column, CreateDateColumn, Index, Table, Timestamp, type Generated } from '@immich/sql-tools';
import { PrimaryGeneratedUuidV7Column } from 'src/decorators.js';

// A member's nickname for a space person removed while the person still exists
// (specs/2026-12-04-space-people-sync-design.md). Written by shared_space_person_alias_delete_audit.
@Table('shared_space_person_alias_audit')
@Index({ name: 'shared_space_person_alias_audit_userId_id_idx', columns: ['userId', 'id'] })
export class SharedSpacePersonAliasAuditTable {
  @PrimaryGeneratedUuidV7Column()
  id!: Generated<string>;

  @Column({ type: 'uuid' })
  userId!: string;

  @Column({ type: 'uuid' })
  personId!: string;

  @CreateDateColumn({ default: () => 'clock_timestamp()', index: true })
  deletedAt!: Generated<Timestamp>;
}
