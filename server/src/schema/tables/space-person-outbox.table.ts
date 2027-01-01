import {
  Check,
  Column,
  CreateDateColumn,
  Index,
  PrimaryGeneratedColumn,
  Table,
  type Generated,
  type Timestamp,
} from '@immich/sql-tools';

@Table('space_person_outbox')
@Index({ name: 'space_person_outbox_revision_idx', columns: ['revision'] })
@Index({ name: 'space_person_outbox_ready_idx', columns: ['nextAttemptAt', 'id'] })
@Index({
  name: 'space_person_outbox_evaluate_idx',
  columns: ['revision', 'faceId', 'faceUpdateId'],
  unique: true,
  where: "kind = 'evaluate'",
})
@Index({ name: 'space_person_outbox_match_idx', columns: ['createId'], unique: true, where: "kind = 'matchSpace'" })
@Check({
  name: 'space_person_outbox_kind_check',
  expression: `(kind IN ('evaluate', 'backfill') AND revision IS NOT NULL AND "faceId" IS NOT NULL AND "faceUpdateId" IS NOT NULL) OR (kind = 'matchSpace' AND "createId" IS NOT NULL)`,
})
export class SpacePersonOutboxTable {
  @PrimaryGeneratedColumn()
  id!: Generated<string>;

  @Column({ type: 'text' })
  kind!: 'evaluate' | 'backfill' | 'matchSpace';

  @Column({ type: 'uuid' })
  spaceId!: string;

  @Column({ type: 'uuid' })
  userId!: string;

  @Column({ type: 'uuid' })
  assetId!: string;

  @Column({ type: 'uuid', nullable: true })
  revision!: string | null;

  @Column({ type: 'uuid', nullable: true })
  faceId!: string | null;

  @Column({ type: 'uuid', nullable: true })
  faceUpdateId!: string | null;

  @Column({ type: 'uuid', nullable: true })
  createId!: string | null;

  @CreateDateColumn()
  nextAttemptAt!: Generated<Timestamp>;

  @Column({ type: 'integer', default: 0 })
  attempts!: Generated<number>;

  @CreateDateColumn()
  createdAt!: Generated<Timestamp>;
}
