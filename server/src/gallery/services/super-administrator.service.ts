import { BadRequestException, ForbiddenException, Injectable } from '@nestjs/common';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import type { SuperAdministratorActivityQueryDto } from 'src/gallery/dtos/super-administrator.dto.js';
import { isSuperAdministrator } from 'src/gallery/utils/super-administrator-access.js';
import { BaseService } from 'src/services/base.service.js';

@Injectable()
export class SuperAdministratorService extends BaseService {
  async status(auth: AuthDto) {
    const [available, configured] = await Promise.all([
      isSuperAdministrator(this.accessRepository, auth),
      this.galleryRepositories.superAdministratorRepository.hasAnyAssignment(),
    ]);
    return { available, configured };
  }

  listSpaces(auth: AuthDto) {
    return this.galleryRepositories.superAdministratorRepository.listSpaces(this.actor(auth));
  }

  listActivity(auth: AuthDto, { before, limit = 50 }: SuperAdministratorActivityQueryDto) {
    return this.galleryRepositories.superAdministratorRepository.listActivity(this.actor(auth), { before, limit });
  }

  /** Any signed-in account reads what super-administrators changed on its own photos, albums and Spaces. */
  listChanges(auth: AuthDto, { before, limit = 50 }: SuperAdministratorActivityQueryDto) {
    return this.galleryRepositories.superAdministratorRepository.listChangesForOwner(auth.user.id, { before, limit });
  }

  async listRoles(auth: AuthDto) {
    return this.galleryRepositories.superAdministratorRepository.listRoles(this.actor(auth));
  }

  async grant(auth: AuthDto, userId: string) {
    const changed = await this.galleryRepositories.superAdministratorRepository.grant(this.actor(auth), userId);
    return { changed };
  }

  async revoke(auth: AuthDto, userId: string) {
    const actorId = this.actor(auth);
    if (userId === actorId) {
      // Keeps at least one holder reachable from the web; the operator CLI can still remove the last one.
      throw new BadRequestException(
        'The super-administrator who granted your role or the server operator must revoke it',
      );
    }
    const changed = await this.galleryRepositories.superAdministratorRepository.revoke(actorId, userId);
    return { changed };
  }

  /** Server-local bootstrap and recovery through the admin CLI. */
  async grantFromOperator(email: string) {
    const user = await this.userRepository.getByEmail(email);
    if (!user) {
      throw new Error('User does not exist');
    }
    return this.galleryRepositories.superAdministratorRepository.grantFromOperator(user.id);
  }

  async revokeFromOperator(email: string) {
    const user = await this.userRepository.getByEmail(email);
    if (!user) {
      throw new Error('User does not exist');
    }
    return this.galleryRepositories.superAdministratorRepository.revokeFromOperator(user.id);
  }

  // Role management takes a session of an administrator; API keys and shared links never manage the role. The
  // repository rechecks the role inside its transaction.
  private actor(auth: AuthDto) {
    if (!auth.session || auth.apiKey || auth.sharedLink || !auth.user.isAdmin) {
      throw new ForbiddenException('Only a super-administrator can manage this role');
    }
    return auth.user.id;
  }
}
