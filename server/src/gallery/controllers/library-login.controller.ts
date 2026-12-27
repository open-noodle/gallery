import { Body, Controller, Delete, Get, HttpCode, HttpStatus, Param, Post } from '@nestjs/common';
import { ApiTags } from '@nestjs/swagger';
import { Endpoint, HistoryBuilder } from 'src/decorators.js';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import { ApiTag, Permission } from 'src/enum.js';
import {
  LibraryLoginCreateDto,
  LibraryLoginResponseDto,
  LibraryPeopleResponseDto,
} from 'src/gallery/dtos/library-login.dto.js';
import { LibraryLoginService } from 'src/gallery/services/library-login.service.js';
import { Auth, Authenticated } from 'src/middleware/auth.guard.js';
import { UUIDParamDto } from 'src/validation.js';

@ApiTags(ApiTag.Users)
@Controller('library-people')
export class LibraryPeopleController {
  constructor(private service: LibraryLoginService) {}

  @Get()
  @Authenticated({ permission: Permission.UserRead })
  @Endpoint({
    summary: 'Retrieve who works in the library',
    description: 'Returns the accounts that work in the library the caller works in, and who owns it.',
    history: new HistoryBuilder().added('v4').beta('v4'),
  })
  getLibraryPeople(@Auth() auth: AuthDto): Promise<LibraryPeopleResponseDto> {
    return this.service.getPeople(auth);
  }
}

@ApiTags(ApiTag.UsersAdmin)
@Controller('admin/library-logins')
export class LibraryLoginAdminController {
  constructor(private service: LibraryLoginService) {}

  @Get()
  @Authenticated({ permission: Permission.AdminUserRead, admin: true })
  @Endpoint({
    summary: 'List library logins',
    description: 'Returns every account that works in the library of another account.',
    history: new HistoryBuilder().added('v4').beta('v4'),
  })
  getLibraryLogins(): Promise<LibraryLoginResponseDto[]> {
    return this.service.getAll();
  }

  @Post()
  @Authenticated({ permission: Permission.AdminUserUpdate, admin: true })
  @HttpCode(HttpStatus.NO_CONTENT)
  @Endpoint({
    summary: 'Let an account work in the library of another',
    description:
      'From its next sign-in the account works in the library of the owner: it sees, uploads, edits, deletes and shares as the owner would, without the administrator rights, credentials or settings of the owner. Signs the account out everywhere. Refused while the account has photos of its own.',
    history: new HistoryBuilder().added('v4').beta('v4'),
  })
  createLibraryLogin(@Body() dto: LibraryLoginCreateDto): Promise<void> {
    return this.service.create(dto);
  }

  @Delete(':id')
  @Authenticated({ permission: Permission.AdminUserUpdate, admin: true })
  @HttpCode(HttpStatus.NO_CONTENT)
  @Endpoint({
    summary: 'Return an account to its own library',
    description:
      'The account works in its own, empty library from its next sign-in. What it added stays in the library of the owner. Signs the account out everywhere.',
    history: new HistoryBuilder().added('v4').beta('v4'),
  })
  deleteLibraryLogin(@Param() { id }: UUIDParamDto): Promise<void> {
    return this.service.delete(id);
  }
}
