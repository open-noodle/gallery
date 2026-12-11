import {
  Column,
  CreateDateColumn,
  PrimaryColumn,
  PrimaryGeneratedColumn,
  Table,
  type Generated,
  type Timestamp,
} from '@immich/sql-tools';

@Table('super_administrator_context')
export class SuperAdministratorContextTable {
  @PrimaryColumn({ type: 'uuid' })
  sessionId!: string;

  @Column({ type: 'uuid' })
  actorId!: string;

  @Column({ type: 'text' })
  tokenHash!: string;

  @Column({ type: 'timestamp with time zone' })
  expiresAt!: Timestamp;
}

@Table('super_administrator_audit')
export class SuperAdministratorAuditTable {
  @PrimaryGeneratedColumn()
  id!: Generated<string>;

  // Keep the attribution even after the associated users or photo are deleted.
  @Column({ type: 'uuid' })
  actorId!: string;

  @Column({ type: 'uuid', nullable: true })
  ownerId!: string | null;

  @Column({ type: 'uuid', nullable: true })
  assetId!: string | null;

  @Column({ type: 'text' })
  operation!: 'context.enter' | 'context.exit' | 'asset.date.update';

  @CreateDateColumn()
  createdAt!: Generated<Timestamp>;
}
