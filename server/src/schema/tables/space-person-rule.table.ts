import {
  Check,
  Column,
  CreateDateColumn,
  ForeignKeyConstraint,
  Index,
  Table,
  UpdateDateColumn,
  type Generated,
  type Timestamp,
} from '@immich/sql-tools';
import { SharedSpaceMemberTable } from 'src/schema/tables/shared-space-member.table.js';

@Table('space_person_rule')
@ForeignKeyConstraint({
  columns: ['spaceId', 'userId'],
  referenceTable: () => SharedSpaceMemberTable,
  referenceColumns: ['spaceId', 'userId'],
  onDelete: 'CASCADE',
  index: false,
})
@Index({ name: 'space_person_rule_active_idx', columns: ['userId', 'personGroupId'], where: "state = 'active'" })
@Index({ name: 'space_person_rule_person_idx', columns: ['personGroupId'] })
@Check({ name: 'space_person_rule_mode_check', expression: "mode IN ('review', 'automatic')" })
@Check({
  name: 'space_person_rule_state_check',
  expression: `(state = 'needsSelection' AND "personGroupId" IS NULL) OR (state = 'paused' AND "personGroupId" IS NOT NULL) OR (state = 'active' AND "personGroupId" IS NOT NULL AND "enabledAt" IS NOT NULL)`,
})
export class SpacePersonRuleTable {
  @Column({ type: 'uuid', primary: true })
  spaceId!: string;

  @Column({ type: 'uuid', primary: true })
  userId!: string;

  @Column({ type: 'uuid' })
  memberCreateId!: string;

  @Column({ type: 'uuid', nullable: true })
  personGroupId!: string | null;

  @Column({ type: 'text' })
  mode!: 'review' | 'automatic';

  @Column({ type: 'text' })
  state!: 'active' | 'paused' | 'needsSelection';

  @Column({ type: 'uuid' })
  revision!: string;

  @Column({ type: 'timestamp with time zone', nullable: true })
  enabledAt!: Timestamp | null;

  @CreateDateColumn()
  createdAt!: Generated<Timestamp>;

  @UpdateDateColumn()
  updatedAt!: Generated<Timestamp>;
}
