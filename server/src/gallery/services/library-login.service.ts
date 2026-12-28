import { BadRequestException, Injectable, NotFoundException } from '@nestjs/common';
import { OnEvent } from 'src/decorators.js';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import { mapUser } from 'src/dtos/user.dto.js';
import type {
  LibraryLoginCreateDto,
  LibraryLoginResponseDto,
  LibraryPeopleResponseDto,
} from 'src/gallery/dtos/library-login.dto.js';
import type { LibraryLoginProblem, LibraryLoginRow } from 'src/gallery/repositories/library-login.repository.js';
import { libraryOwnerId, loginId } from 'src/gallery/utils/library-login.js';
import type { ArgOf } from 'src/repositories/event.repository.js';
import { BaseService } from 'src/services/base.service.js';

/** `reason` in the answer names the problem, for clients that translate it. */
const problems: Record<LibraryLoginProblem, string> = {
  taken: 'This account already works in another library',
  'has-logins': 'Other accounts work in the library of this account',
  'owner-is-login': 'The owner works in another library',
  'has-photos': 'This account has photos of its own (the trash counts), which it could no longer reach',
};

// Long enough for the apps to be told that their session is over (NotificationService.onSessionDelete waits 500 ms).
const DISCONNECT_DELAY = 2000;

const mapLibraryLogin = ({ userId, ownerId, createdAt }: LibraryLoginRow): LibraryLoginResponseDto => ({
  userId,
  ownerId,
  createdAt: createdAt.toISOString(),
});

/** Logins that work in another account's library (specs/2026-12-27-library-logins-design.md). */
@Injectable()
export class LibraryLoginService extends BaseService {
  async getPeople(auth: AuthDto): Promise<LibraryPeopleResponseDto> {
    const ownerId = libraryOwnerId(auth);
    const people = await this.libraryLoginRepository.getPeople(ownerId);
    return { ownerId, loginId: loginId(auth), people: people.map((user) => mapUser(user)) };
  }

  async getAll(): Promise<LibraryLoginResponseDto[]> {
    const rows = await this.libraryLoginRepository.getAll();
    return rows.map((row) => mapLibraryLogin(row));
  }

  async create({ userId, ownerId }: LibraryLoginCreateDto): Promise<void> {
    if (userId === ownerId) {
      throw new BadRequestException('An account always works in its own library');
    }
    for (const id of [userId, ownerId]) {
      if (!(await this.userRepository.get(id, { withDeleted: false }))) {
        throw new BadRequestException('User not found');
      }
    }

    const problem = await this.libraryLoginRepository.create(userId, ownerId);
    if (problem) {
      throw new BadRequestException({ message: problems[problem], reason: problem });
    }
    await this.signOut(userId);
  }

  async delete(userId: string): Promise<void> {
    if (!(await this.libraryLoginRepository.delete(userId))) {
      throw new NotFoundException('This account works in its own library');
    }
    await this.signOut(userId);
  }

  /** Deleting an owner, also when it can still be restored, returns its logins to their own libraries. */
  @OnEvent({ name: 'UserTrash' })
  async onUserTrash({ id }: ArgOf<'UserTrash'>): Promise<void> {
    for (const { userId, ownerId } of await this.libraryLoginRepository.getAll()) {
      if (ownerId === id) {
        await this.delete(userId);
      }
    }
  }

  /** The apps keep a copy of the library under the id they signed in with, so a login that changes library starts over. */
  private async signOut(userId: string) {
    const sessions = await this.sessionRepository.getByUserId(userId);
    await this.sessionRepository.invalidateAll({ userId });
    for (const { id } of sessions) {
      await this.eventRepository.emit('SessionDelete', { sessionId: id });
    }
    setTimeout(() => this.websocketRepository.disconnectUser(userId), DISCONNECT_DELAY).unref();
  }
}
