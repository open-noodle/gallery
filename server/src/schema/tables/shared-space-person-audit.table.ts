import { Column, CreateDateColumn, Index, Table, Timestamp, type Generated } from '@immich/sql-tools';
import { PrimaryGeneratedUuidV7Column } from 'src/decorators.js';

// A space person deleted while its space still exists, for the space people sync delete stream
// (specs/2026-12-04-space-people-sync-design.md). Written by shared_space_person_delete_audit.
@Table('shared_space_person_audit')
@Index({ name: 'shared_space_person_audit_spaceId_id_idx', columns: ['spaceId', 'id'] })
export class SharedSpacePersonAuditTable {
  @PrimaryGeneratedUuidV7Column()
  id!: Generated<string>;

  @Column({ type: 'uuid' })
  spaceId!: string;

  @Column({ type: 'uuid' })
  personId!: string;

  @CreateDateColumn({ default: () => 'clock_timestamp()', index: true })
  deletedAt!: Generated<Timestamp>;
}
