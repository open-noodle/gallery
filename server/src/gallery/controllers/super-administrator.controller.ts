import { Controller, Delete, Get, Header, Param, Put, Query, applyDecorators } from '@nestjs/common';
import { ApiExcludeController } from '@nestjs/swagger';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import { SuperAdministratorActivityQueryDto } from 'src/gallery/dtos/super-administrator.dto.js';
import { SuperAdministratorService } from 'src/gallery/services/super-administrator.service.js';
import { Auth, Authenticated } from 'src/middleware/auth.guard.js';
import { UUIDParamDto } from 'src/validation.js';

const SuperAdministrationRoute = () =>
  applyDecorators(Authenticated({ admin: true }), Header('Cache-Control', 'private, no-store'));

// Role management for the Gallery web app. The cross-user access itself goes through the ordinary endpoints
// (src/gallery/utils/super-administrator-access.ts). Excluded from generated client contracts.
@ApiExcludeController()
@Controller('gallery/super-administration')
export class SuperAdministratorController {
  constructor(private service: SuperAdministratorService) {}

  @Get('status')
  @SuperAdministrationRoute()
  status(@Auth() auth: AuthDto) {
    return this.service.status(auth);
  }

  @Get('spaces')
  @SuperAdministrationRoute()
  listSpaces(@Auth() auth: AuthDto) {
    return this.service.listSpaces(auth);
  }

  @Get('activity')
  @SuperAdministrationRoute()
  listActivity(@Auth() auth: AuthDto, @Query() query: SuperAdministratorActivityQueryDto) {
    return this.service.listActivity(auth, query);
  }

  // The account's own changes: open to every signed-in user, not only administrators.
  @Get('changes')
  @Authenticated()
  @Header('Cache-Control', 'private, no-store')
  listChanges(@Auth() auth: AuthDto, @Query() query: SuperAdministratorActivityQueryDto) {
    return this.service.listChanges(auth, query);
  }

  @Get('roles')
  @SuperAdministrationRoute()
  listRoles(@Auth() auth: AuthDto) {
    return this.service.listRoles(auth);
  }

  @Put('roles/:id')
  @SuperAdministrationRoute()
  grant(@Auth() auth: AuthDto, @Param() { id }: UUIDParamDto) {
    return this.service.grant(auth, id);
  }

  @Delete('roles/:id')
  @SuperAdministrationRoute()
  revoke(@Auth() auth: AuthDto, @Param() { id }: UUIDParamDto) {
    return this.service.revoke(auth, id);
  }
}
