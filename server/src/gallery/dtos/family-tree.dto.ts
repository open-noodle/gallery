import { createZodDto } from '@immich/nestjs-standard-schema/zod';
import z from 'zod';
import { UserResponseSchema } from 'src/dtos/user.dto.js';
import { ScopedPersonProfileRefSchema, ScopedPrimaryProfileSchema } from 'src/gallery/dtos/person.dto.js';
import { FamilyOperationType, FamilyParentKind, FamilyPartnershipStatus, FamilyTreeRole } from 'src/gallery/enum.js';
import { isFamilyDate } from 'src/gallery/utils/family-dates.js';

export const FamilyTreeRoleSchema = z
  .enum(FamilyTreeRole)
  .describe('Role on a family tree')
  .meta({ id: 'FamilyTreeRole' });
const FamilyTreeShareRoleSchema = z
  .enum([FamilyTreeRole.Viewer, FamilyTreeRole.Editor])
  .describe('Role given by a direct share')
  .meta({ id: 'FamilyTreeShareRole' });
const FamilyPartnershipStatusSchema = z
  .enum(FamilyPartnershipStatus)
  .describe('Partnership status')
  .meta({ id: 'FamilyPartnershipStatus' });
const FamilyParentKindSchema = z
  .enum(FamilyParentKind)
  .describe('How a parent is a parent')
  .meta({ id: 'FamilyParentKind' });
const FamilyOperationTypeSchema = z
  .enum(FamilyOperationType)
  .describe('What an operation does')
  .meta({ id: 'FamilyOperationType' });

const treeName = z.string().trim().min(1).max(200);
const familyDate = z
  .string()
  .refine(isFamilyDate, 'Must be YYYY, YYYY-MM or YYYY-MM-DD')
  .describe('A date as YYYY, YYYY-MM or YYYY-MM-DD');

// ---------- requests ----------

const FamilyTreeCreateSchema = z
  .object({ name: treeName.describe('Tree name'), spaceId: z.uuidv4().optional().describe('Space to share it into') })
  .meta({ id: 'FamilyTreeCreateDto' });
const FamilyTreeUpdateSchema = z.object({ name: treeName.describe('Tree name') }).meta({ id: 'FamilyTreeUpdateDto' });
const FamilyTreeListQuerySchema = z
  .object({ spaceId: z.uuidv4().optional().describe('Only trees shared into this space') })
  .meta({ id: 'FamilyTreeListQueryDto' });
const FamilyTreeSpaceCountQuerySchema = z
  .object({ spaceId: z.uuidv4().describe('Space ID') })
  .meta({ id: 'FamilyTreeSpaceCountQueryDto' });
const FamilyTreeUserShareSchema = z.object({ role: FamilyTreeShareRoleSchema }).meta({ id: 'FamilyTreeUserShareDto' });
const FamilyTreePeopleQuerySchema = z
  .object({
    query: z.string().max(200).optional().describe('Name to look for'),
    spaceId: z.uuidv4().optional().describe('Linked space whose people come first'),
  })
  .meta({ id: 'FamilyTreePeopleQueryDto' });
const FamilyTreeCandidatesQuerySchema = z
  .object({ query: z.string().trim().min(1).max(200).describe('Name to look for') })
  .meta({ id: 'FamilyTreeCandidatesQueryDto' });
const FamilySelfUpdateSchema = z
  .object({ profile: ScopedPersonProfileRefSchema.describe('The person you are') })
  .meta({ id: 'FamilySelfUpdateDto' });

// Flat rather than a discriminated union, which does not survive the Dart generator. Which fields an operation reads is
// decided by its type (src/gallery/utils/family-operations.ts).
const FamilyOperationSchema = z
  .object({
    type: FamilyOperationTypeSchema,
    memberId: z.uuidv4().optional().describe('The person the operation is about (the child, for a parent)'),
    otherMemberId: z.uuidv4().optional().describe('The other person: partner, parent, or the placeholder to take'),
    partnershipId: z.uuidv4().optional().describe('Partnership ID'),
    parentIds: z.array(z.uuidv4()).max(2).optional().describe('Main parents to set'),
    expectedParentIds: z.array(z.uuidv4()).max(2).optional().describe('Main parents the editor saw'),
    keepReplaced: z.boolean().optional().describe('Keep replaced main parents as extra parents'),
    keepPlace: z.boolean().optional().describe('Leave a placeholder where the person was'),
    version: z.int().optional().describe('Version the editor saw'),
    name: z.string().trim().max(200).optional().describe('Name'),
    isPlaceholder: z.boolean().optional().describe('Whether this is a place kept for someone unnamed'),
    born: familyDate.nullable().optional().describe('Birth date'),
    died: familyDate.nullable().optional().describe('Death date'),
    bornApprox: z.boolean().optional().describe('Whether the birth date is approximate'),
    diedApprox: z.boolean().optional().describe('Whether the death date is approximate'),
    isDeceased: z.boolean().optional().describe('Whether the person has died'),
    notes: z.string().max(10_000).optional().describe('Notes'),
    status: FamilyPartnershipStatusSchema.optional(),
    startDate: familyDate.nullable().optional().describe('Start of the partnership'),
    endDate: familyDate.nullable().optional().describe('End of the partnership'),
    kind: FamilyParentKindSchema.nullable().optional(),
    isMain: z.boolean().optional().describe('Whether a parent is drawn as a main parent'),
    profile: ScopedPersonProfileRefSchema.optional().describe('Recognised person to link'),
    sourceTreeId: z.uuidv4().optional().describe('Tree to copy from'),
    sourceMemberId: z.uuidv4().optional().describe('Person to copy'),
    link: z.boolean().optional().describe('Keep the copy in step with its source'),
    syncId: z.uuidv4().optional().describe('Agreement to end'),
  })
  .meta({ id: 'FamilyOperationDto' });
const FamilyTreeChangesSchema = z
  .object({ operations: z.array(FamilyOperationSchema).min(1).max(500).describe('Operations, applied as one change') })
  .meta({ id: 'FamilyTreeChangesDto' });

const FamilyTreeMemberParamSchema = z
  .object({ id: z.uuidv4(), memberId: z.uuidv4() })
  .meta({ id: 'FamilyTreeMemberParamDto' });
const FamilyTreeUserParamSchema = z
  .object({ id: z.uuidv4(), userId: z.uuidv4() })
  .meta({ id: 'FamilyTreeUserParamDto' });
const FamilyTreeSpaceParamSchema = z
  .object({ id: z.uuidv4(), spaceId: z.uuidv4() })
  .meta({ id: 'FamilyTreeSpaceParamDto' });
const FamilyTreeChangeParamSchema = z
  .object({ id: z.uuidv4(), changeId: z.uuidv4() })
  .meta({ id: 'FamilyTreeChangeParamDto' });

const FamilyTreePortraitQuerySchema = z
  .object({ version: z.coerce.number().int().describe('Version of the person the editor saw') })
  .meta({ id: 'FamilyTreePortraitQueryDto' });
const FamilyTreePortraitUploadSchema = z
  .object({ file: z.any().meta({ type: 'string', format: 'binary' }) })
  .meta({ id: 'FamilyTreePortraitUploadDto' });

// ---------- responses ----------

const FamilyTreeProfileSchema = ScopedPrimaryProfileSchema.extend({
  filterId: z.string().optional().describe('Search filter token'),
  updatedAt: z.string().optional().describe('When the profile last changed, for thumbnail caching'),
}).meta({ id: 'FamilyTreeProfile' });

const FamilyMemberSyncSchema = z
  .object({
    id: z.uuid().describe('Agreement ID'),
    treeId: z.uuid().optional().describe('The other tree, when you can open it'),
    treeName: z.string().optional().describe('Its name, when you can open it'),
  })
  .meta({ id: 'FamilyMemberSyncDto' });

const FamilyMemberSchema = z
  .object({
    id: z.uuid().describe('Member ID'),
    name: z.string().describe('Name'),
    isPlaceholder: z.boolean().describe('Whether this is a place kept for someone unnamed'),
    born: z.string().nullable().describe('Birth date'),
    died: z.string().nullable().describe('Death date'),
    bornApprox: z.boolean().describe('Whether the birth date is approximate'),
    diedApprox: z.boolean().describe('Whether the death date is approximate'),
    isDeceased: z.boolean().describe('Whether the person has died'),
    notes: z.string().describe('Notes'),
    portraitVersion: z.string().optional().describe('Set when there is an uploaded portrait'),
    profile: FamilyTreeProfileSchema.optional().describe('The recognised person, when you can see them'),
    profileName: z
      .string()
      .optional()
      .describe('The name of the recognised person, when you can see them and the tree has none'),
    isMe: z.boolean().optional().describe('Whether this is you'),
    sameAs: z.array(z.uuid()).optional().describe('Other members linked to the same recognised person'),
    version: z.int().optional().describe('Row version, for editors'),
    hasHiddenLink: z.boolean().optional().describe('Linked to someone you cannot see, for editors'),
    syncs: z.array(FamilyMemberSyncSchema).optional().describe('Agreements with other trees, for editors'),
  })
  .meta({ id: 'FamilyMemberResponseDto' });

const FamilyPartnershipSchema = z
  .object({
    id: z.uuid().describe('Partnership ID'),
    memberAId: z.uuid().describe('One partner'),
    memberBId: z.uuid().describe('The other partner'),
    status: FamilyPartnershipStatusSchema,
    startDate: z.string().nullable().describe('Start'),
    endDate: z.string().nullable().describe('End'),
    version: z.int().optional().describe('Row version, for editors'),
  })
  .meta({ id: 'FamilyPartnershipResponseDto' });

const FamilyParentSchema = z
  .object({
    childId: z.uuid().describe('Child'),
    parentId: z.uuid().describe('Parent'),
    kind: FamilyParentKindSchema.nullable(),
    isMain: z.boolean().describe('Whether drawn as a main parent'),
    version: z.int().optional().describe('Row version, for editors'),
  })
  .meta({ id: 'FamilyParentResponseDto' });

const FamilyTreeSpaceSchema = z
  .object({ id: z.uuid().describe('Space ID'), name: z.string().describe('Space name') })
  .meta({ id: 'FamilyTreeSpaceDto' });
const FamilyTreeUserSchema = z
  .object({ user: UserResponseSchema, role: FamilyTreeShareRoleSchema })
  .meta({ id: 'FamilyTreeUserDto' });

const treeSummary = {
  id: z.uuid().describe('Tree ID'),
  name: z.string().describe('Tree name'),
  role: FamilyTreeRoleSchema,
  spaces: z.array(FamilyTreeSpaceSchema).describe('Spaces it is shared into, as far as you may know'),
  sharedWithYou: z.boolean().describe('Whether it was shared with you directly'),
  users: z.array(FamilyTreeUserSchema).optional().describe('Direct shares, for the owner'),
};

const FamilyTreeSummarySchema = z
  .object({
    ...treeSummary,
    peopleCount: z.int().min(0).describe('People in the tree, placeholders not counted'),
    since: z.string().nullable().describe('Earliest birth year'),
    members: z.array(FamilyMemberSchema).optional().describe('Preview, absent for a large tree'),
    partnerships: z.array(FamilyPartnershipSchema).optional(),
    parents: z.array(FamilyParentSchema).optional(),
    openingMemberId: z.uuid().nullable().optional(),
  })
  .meta({ id: 'FamilyTreeSummaryResponseDto' });

const FamilyTreeResponseSchema = z
  .object({
    ...treeSummary,
    members: z.array(FamilyMemberSchema),
    partnerships: z.array(FamilyPartnershipSchema),
    parents: z.array(FamilyParentSchema),
    openingMemberId: z.uuid().nullable().describe('Whose line the tree opens on'),
    revision: z.int().optional().describe('Tree revision, for editors'),
  })
  .meta({ id: 'FamilyTreeResponseDto' });

const FamilyTreeChangeResponseSchema = z
  .object({ changeId: z.uuid().nullable().describe('Use it to undo'), tree: FamilyTreeResponseSchema })
  .meta({ id: 'FamilyTreeChangeResponseDto' });

const FamilyTreeMatchSchema = z
  .object({
    treeId: z.uuid().describe('Tree you can edit'),
    treeName: z.string().describe('Its name'),
    memberId: z.uuid().describe('The person there'),
    name: z.string().describe('Their name there'),
    born: z.string().nullable(),
    died: z.string().nullable(),
    portraitVersion: z.string().optional(),
    profile: FamilyTreeProfileSchema.optional(),
  })
  .meta({ id: 'FamilyTreeMatchDto' });

const FamilyTreePersonSchema = z
  .object({
    name: z.string().describe('Name'),
    birthDate: z.string().nullable().describe('Birth date'),
    profile: FamilyTreeProfileSchema,
    matches: z.array(FamilyTreeMatchSchema).describe('The same person in other trees you can edit'),
  })
  .meta({ id: 'FamilyTreePersonResponseDto' });

const FamilyTreeSpaceCountSchema = z.object({ count: z.int().min(0) }).meta({ id: 'FamilyTreeSpaceCountResponseDto' });
const FamilySelfSchema = z
  .object({ profile: FamilyTreeProfileSchema.nullable().describe('The person you are, when you can still see them') })
  .meta({ id: 'FamilySelfResponseDto' });

export class FamilyTreeCreateDto extends createZodDto(FamilyTreeCreateSchema) {}
export class FamilyTreeUpdateDto extends createZodDto(FamilyTreeUpdateSchema) {}
export class FamilyTreeListQueryDto extends createZodDto(FamilyTreeListQuerySchema) {}
export class FamilyTreeSpaceCountQueryDto extends createZodDto(FamilyTreeSpaceCountQuerySchema) {}
export class FamilyTreeUserShareDto extends createZodDto(FamilyTreeUserShareSchema) {}
export class FamilyTreePeopleQueryDto extends createZodDto(FamilyTreePeopleQuerySchema) {}
export class FamilyTreeCandidatesQueryDto extends createZodDto(FamilyTreeCandidatesQuerySchema) {}
export class FamilySelfUpdateDto extends createZodDto(FamilySelfUpdateSchema) {}
export class FamilyOperationDto extends createZodDto(FamilyOperationSchema) {}
export class FamilyTreeChangesDto extends createZodDto(FamilyTreeChangesSchema) {}
export class FamilyTreeMemberParamDto extends createZodDto(FamilyTreeMemberParamSchema) {}
export class FamilyTreeUserParamDto extends createZodDto(FamilyTreeUserParamSchema) {}
export class FamilyTreeSpaceParamDto extends createZodDto(FamilyTreeSpaceParamSchema) {}
export class FamilyTreeChangeParamDto extends createZodDto(FamilyTreeChangeParamSchema) {}
export class FamilyTreePortraitQueryDto extends createZodDto(FamilyTreePortraitQuerySchema) {}
export class FamilyTreePortraitUploadDto extends createZodDto(FamilyTreePortraitUploadSchema) {}
export class FamilyTreeSummaryResponseDto extends createZodDto(FamilyTreeSummarySchema) {}
export class FamilyTreeResponseDto extends createZodDto(FamilyTreeResponseSchema) {}
export class FamilyTreeChangeResponseDto extends createZodDto(FamilyTreeChangeResponseSchema) {}
export class FamilyTreeMatchDto extends createZodDto(FamilyTreeMatchSchema) {}
export class FamilyTreePersonResponseDto extends createZodDto(FamilyTreePersonSchema) {}
export class FamilyTreeSpaceCountResponseDto extends createZodDto(FamilyTreeSpaceCountSchema) {}
export class FamilySelfResponseDto extends createZodDto(FamilySelfSchema) {}
export type FamilyTreeProfileDto = z.infer<typeof FamilyTreeProfileSchema>;
export type FamilyMemberResponseDto = z.infer<typeof FamilyMemberSchema>;
