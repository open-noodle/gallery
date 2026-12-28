import { Column, CreateDateColumn, Index, Table, Timestamp, type Generated } from '@immich/sql-tools';
import { PrimaryGeneratedUuidV7Column } from 'src/decorators.js';

// gallery-fork: an unmark, for the owner's own private-flag delete stream, which PR 4 of the design adds
// (specs/2026-12-27-private-mode-design.md, "Sync"). Filled by asset_private_delete_audit; an asset deleted outright
// leaves no row here, since AssetDeleteV1 already tells the phones.
@Table('asset_private_audit')
@Index({ name: 'asset_private_audit_ownerId_id_idx', columns: ['ownerId', 'id'] })
export class AssetPrivateAuditTable {
  @PrimaryGeneratedUuidV7Column()
  id!: Generated<string>;

  @Column({ type: 'uuid', index: true })
  assetId!: string;

  @Column({ type: 'uuid' })
  ownerId!: string;

  @CreateDateColumn({ default: () => 'clock_timestamp()', index: true })
  deletedAt!: Generated<Timestamp>;
}
