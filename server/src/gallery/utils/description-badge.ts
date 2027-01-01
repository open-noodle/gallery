import { sql } from 'kysely';

/**
The grid's description badge (specs/2027-01-01-description-badge-design.md): whether the asset's description holds more
than white space. Only this yes/no leaves the server, never the text, and `getTimeBucket` selects it only when the
caller may see the metadata.
*/
export const hasDescription = sql<boolean>`"asset_exif"."description" ~ '\\S'`.as('hasDescription');
