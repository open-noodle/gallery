import { ForbiddenException } from '@nestjs/common';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import type { UserAdminUpdateDto } from 'src/dtos/user.dto.js';
import type { GalleryRepositories } from 'src/gallery/repositories/index.js';

type Target = { id: string; email?: string; isAdmin?: boolean };

// Ordinary account management must not become a way into a super-administrator account. While an account holds a role
// assignment, nobody else can reset its password or PIN, change its email, change its administrator flag or delete it
// through the admin user endpoints, other super-administrators included. Revoke the role first, or use the server CLI.
// Name, quota, storage label, avatar and the forced password change stay available, since they do not hand over the
// account. The holder's own changes go through unchanged.
//
// Called with a `dto` from `UserAdminService.update`, and without one (a deletion) from `UserAdminService.delete`.
export const guardSuperAdministratorAccount = async (
  repositories: GalleryRepositories,
  auth: AuthDto,
  target: Target,
  dto?: UserAdminUpdateDto,
) => {
  if (auth.user.id === target.id || (dto && !isTakeoverChange(target, dto))) {
    return;
  }
  if (await repositories.superAdministratorRepository.hasAssignment(target.id)) {
    throw new ForbiddenException(
      'This account holds super-administration. Revoke the role before changing its sign-in details or removing it.',
    );
  }
};

// The admin edit form always sends email and isAdmin, so only a changed value counts.
const isTakeoverChange = (target: Target, dto: UserAdminUpdateDto) =>
  !!dto.password ||
  dto.pinCode !== undefined ||
  (dto.email !== undefined && dto.email.toLowerCase() !== target.email?.toLowerCase()) ||
  (dto.isAdmin !== undefined && dto.isAdmin !== target.isAdmin);
