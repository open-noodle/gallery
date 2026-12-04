import { Column, CreateDateColumn, Index, Table, Timestamp, type Generated } from '@immich/sql-tools';
import { PrimaryGeneratedUuidV7Column } from 'src/decorators.js';

// A person_identity row removed, or rewritten to another key (the old row)
// (specs/2026-12-04-space-people-sync-design.md).
@Table('person_identity_audit')
@Index({ name: 'person_identity_audit_ownerId_id_idx', columns: ['ownerId', 'id'] })
export class PersonIdentityAuditTable {
  @PrimaryGeneratedUuidV7Column()
  id!: Generated<string>;

  @Column({ type: 'uuid' })
  ownerId!: string;

  @Column({ type: 'uuid' })
  personGroupId!: string;

  @Column({ type: 'uuid' })
  identityId!: string;

  @CreateDateColumn({ default: () => 'clock_timestamp()', index: true })
  deletedAt!: Generated<Timestamp>;
}
