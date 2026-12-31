import { sql, type SqlBool } from 'kysely';
import { SharedSpaceRole } from 'src/enum.js';

/**
What a member of a space may do. A role is a named set of these; the built-in roles are presets.
Proof of concept: only the capabilities below are checked by capability. Every other space check still reads
`shared_space_member.role`, which for a custom role holds the strongest built-in role it fully covers (`projectRole`).
*/
export enum SpaceCapability {
  AssetAdd = 'asset.add',
  AssetRemove = 'asset.remove',
  AssetEdit = 'asset.edit',
  AssetArchive = 'asset.archive',
  AssetTrash = 'asset.trash',
  RoleManage = 'role.manage',
}

const EDITOR = [SpaceCapability.AssetAdd, SpaceCapability.AssetRemove, SpaceCapability.AssetEdit];

export const rolePresets: Record<SharedSpaceRole, readonly SpaceCapability[]> = {
  [SharedSpaceRole.Viewer]: [],
  [SharedSpaceRole.Editor]: EDITOR,
  [SharedSpaceRole.Owner]: Object.values(SpaceCapability),
};

/** Capabilities that act on a member's own photos, so the photo's owner has to allow them too. */
export const delegableCapabilities = [
  SpaceCapability.AssetEdit,
  SpaceCapability.AssetArchive,
  SpaceCapability.AssetTrash,
] as const;
export type DelegableCapability = (typeof delegableCapabilities)[number];

type MemberRole = { role: string; roleCapabilities?: string[] | null };

export const capabilitiesOf = ({ role, roleCapabilities }: MemberRole): ReadonlySet<string> =>
  new Set(roleCapabilities ?? rolePresets[role as SharedSpaceRole]);

/**
The value `shared_space_member.role` holds for a member with a custom role. Older apps, stock code paths and every
check not converted to capabilities read it, so it must never say more than the role grants. Never `owner`.
*/
export const projectRole = (capabilities: readonly string[]): SharedSpaceRole =>
  EDITOR.every((capability) => capabilities.includes(capability)) ? SharedSpaceRole.Editor : SharedSpaceRole.Viewer;

/** SQL twin of `capabilitiesOf(member).has(capability)`, over a `shared_space_member` row named `member`. */
export const memberCan = (member: string, capability: SpaceCapability) => {
  const roles = Object.values(SharedSpaceRole).filter((role) => rolePresets[role].includes(capability));
  return sql<SqlBool>`case when ${sql.ref(`${member}.roleId`)} is null
    then ${sql.ref(`${member}.role`)} in (${sql.join(roles)})
    else exists (
      select 1 from "shared_space_role"
      where "shared_space_role"."id" = ${sql.ref(`${member}.roleId`)}
        and ${capability} = any("shared_space_role"."capabilities")
    ) end`;
};

/** The photo owner, as a member of the same space, lets the space's roles use `capability` on their photos. */
export const memberDelegates = (member: string, capability: DelegableCapability) =>
  sql<SqlBool>`${capability} = any(${sql.ref(`${member}.delegates`)})`;
