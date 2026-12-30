import { ForeignKeyColumn, Table } from '@immich/sql-tools';
import { AlbumTable } from 'src/schema/tables/album.table.js';
import { TagTable } from 'src/schema/tables/tag.table.js';

// gallery-fork: which tags are on which album, the album twin of Immich's `tag_asset`
// (specs/2026-12-30-album-tags-design.md). A tag belongs to one user, so a row is that user's alone: nobody else the
// album is shared with sees it.
@Table('album_tag')
export class AlbumTagTable {
  @ForeignKeyColumn(() => TagTable, { onUpdate: 'CASCADE', onDelete: 'CASCADE', primary: true, index: false })
  tagId!: string;

  @ForeignKeyColumn(() => AlbumTable, { onUpdate: 'CASCADE', onDelete: 'CASCADE', primary: true })
  albumId!: string;
}
