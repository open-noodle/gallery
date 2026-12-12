import { BadRequestException, ForbiddenException, Injectable } from '@nestjs/common';
import { createHash, createHmac, randomBytes, timingSafeEqual } from 'node:crypto';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import { CacheControl, JobName } from 'src/enum.js';
import type {
  SuperAdministratorAssetQueryDto,
  SuperAdministratorDateDto,
} from 'src/gallery/dtos/super-administrator.dto.js';
import { BaseService } from 'src/services/base.service.js';
import { mimeTypes } from 'src/utils/mime-types.js';

const CONTEXT_DURATION = 15 * 60 * 1000;
const TOKEN_PATTERN = /^[\w-]{43}$/;
const hash = (value: string) => createHash('sha256').update(value).digest();

@Injectable()
export class SuperAdministratorService extends BaseService {
  async status(auth: AuthDto) {
    const assignment = this.assignment(auth);
    const available =
      !!assignment &&
      (await this.galleryRepositories.superAdministratorRepository.isActiveSuperAdministrator(assignment.actorId));
    return { available };
  }

  async enter(auth: AuthDto, suppliedKey?: string) {
    const assignment = this.assignment(auth);
    if (
      !assignment ||
      !suppliedKey ||
      !TOKEN_PATTERN.test(suppliedKey) ||
      !timingSafeEqual(hash(suppliedKey), hash(assignment.key))
    ) {
      throw new ForbiddenException('Super-administration is unavailable or the access key is incorrect');
    }
    const token = randomBytes(32).toString('base64url');
    const expiresAt = new Date(Date.now() + CONTEXT_DURATION);
    await this.galleryRepositories.superAdministratorRepository.enter(this.context(auth, token), expiresAt);
    return { token, expiresAt };
  }

  async exit(auth: AuthDto, token?: string) {
    return this.galleryRepositories.superAdministratorRepository.exit(this.context(auth, token));
  }

  async list(auth: AuthDto, token: string | undefined, query: SuperAdministratorAssetQueryDto) {
    return this.galleryRepositories.superAdministratorRepository.list(this.context(auth, token), query);
  }

  async thumbnail(auth: AuthDto, token: string | undefined, id: string) {
    const path = await this.galleryRepositories.superAdministratorRepository.thumbnail(this.context(auth, token), id);
    return this.backendMedia.serveFromBackend(path, mimeTypes.lookup(path), CacheControl.None, undefined, 'inline', {
      proxy: true,
    });
  }

  async updateDate(auth: AuthDto, token: string | undefined, id: string, dto: SuperAdministratorDateDto) {
    await this.galleryRepositories.superAdministratorRepository.updateDate(
      this.context(auth, token),
      id,
      dto.dateTimeOriginal,
    );
    try {
      await this.jobRepository.queue({ name: JobName.SidecarWrite, data: { id } });
      return { sidecarQueued: true };
    } catch {
      this.logger.warn(`Could not queue sidecar write after super-administration date update for ${id}`);
      return { sidecarQueued: false };
    }
  }

  async listRoles(auth: AuthDto, token: string | undefined) {
    return this.galleryRepositories.superAdministratorRepository.listRoles(this.context(auth, token));
  }

  async grant(auth: AuthDto, token: string | undefined, userId: string) {
    const granted = await this.galleryRepositories.superAdministratorRepository.grant(
      this.context(auth, token),
      userId,
    );
    return { changed: granted };
  }

  async revoke(auth: AuthDto, token: string | undefined, userId: string) {
    const context = this.context(auth, token);
    if (userId === context.actorId) {
      // Keeps at least one holder reachable from the web; the operator CLI can still remove the last one.
      throw new BadRequestException('Another super-administrator or the server operator must revoke your role');
    }
    const revoked = await this.galleryRepositories.superAdministratorRepository.revoke(context, userId);
    return { changed: revoked };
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

  private assignment(auth: AuthDto) {
    // The role lives in the database; the operator key is a second factor that ordinary account management cannot
    // reveal or reset. Every request rechecks the role inside the repository transaction.
    const key = process.env.GALLERY_SUPER_ADMIN_KEY;
    if (
      !key ||
      !TOKEN_PATTERN.test(key) ||
      !auth.user.isAdmin ||
      !auth.session ||
      auth.apiKey ||
      auth.sharedLink ||
      auth.stockClient
    ) {
      return;
    }
    return { key, actorId: auth.user.id, sessionId: auth.session.id };
  }

  private context(auth: AuthDto, token?: string) {
    const assignment = this.assignment(auth);
    if (!assignment || !token || !TOKEN_PATTERN.test(token)) {
      throw new ForbiddenException('Enter super-administration to continue');
    }
    const tokenHash = createHmac('sha256', assignment.key).update(token).digest('hex');
    return { actorId: assignment.actorId, sessionId: assignment.sessionId, tokenHash };
  }
}
