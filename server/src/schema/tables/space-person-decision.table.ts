import {
  Check,
  Column,
  CreateDateColumn,
  ForeignKeyColumn,
  Index,
  Table,
  UpdateDateColumn,
  type Generated,
  type Timestamp,
} from '@immich/sql-tools';
import { AssetTable } from 'src/schema/tables/asset.table.js';
import { SharedSpaceTable } from 'src/schema/tables/shared-space.table.js';
import { UserTable } from 'src/schema/tables/user.table.js';

@Table('space_person_decision')
@Index({
  name: 'space_person_decision_pending_idx',
  columns: ['userId', 'spaceId', 'revision', 'assetId'],
  where: "status = 'pending'",
})
@Check({
  name: 'space_person_decision_status_check',
  expression: `status IN ('published', 'rejected', 'covered') OR (status = 'pending' AND "faceId" IS NOT NULL AND "faceUpdateId" IS NOT NULL)`,
})
export class SpacePersonDecisionTable {
  @ForeignKeyColumn(() => SharedSpaceTable, { onDelete: 'CASCADE', onUpdate: 'CASCADE', primary: true, index: false })
  spaceId!: string;

  @ForeignKeyColumn(() => UserTable, { onDelete: 'CASCADE', onUpdate: 'CASCADE', primary: true, index: true })
  userId!: string;

  @ForeignKeyColumn(() => AssetTable, { onDelete: 'CASCADE', onUpdate: 'CASCADE', primary: true, index: true })
  assetId!: string;

  @Column({ type: 'text' })
  status!: 'pending' | 'rejected' | 'published' | 'covered';

  @Column({ type: 'uuid' })
  revision!: string;

  @Column({ type: 'uuid', nullable: true })
  faceId!: string | null;

  @Column({ type: 'uuid', nullable: true })
  faceUpdateId!: string | null;

  @Column({ type: 'uuid', nullable: true })
  createId!: string | null;

  @CreateDateColumn()
  createdAt!: Generated<Timestamp>;

  @UpdateDateColumn()
  updatedAt!: Generated<Timestamp>;
}
