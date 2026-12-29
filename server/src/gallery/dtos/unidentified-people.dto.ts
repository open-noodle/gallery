import z from 'zod';
import { stringToBool } from 'src/validation.js';

// The hasUnidentifiedPeople request field (specs/2026-12-26-unidentified-people-filter-design.md). Leaf module, so the
// time bucket, search and map DTOs can all import it.
const description =
  'Only assets with at least one visible face the viewer has no name for: a face of an unnamed person or of no person. People the viewer hid and pets do not count. False is the same as leaving it out';

export const hasUnidentifiedPeopleQuery = stringToBool.optional().describe(description);

export const hasUnidentifiedPeopleBody = z.boolean().optional().describe(description);
