import {
  Body,
  Controller,
  Delete,
  Get,
  Header,
  Headers,
  HttpCode,
  HttpStatus,
  Next,
  Param,
  Post,
  Put,
  Query,
  Res,
  applyDecorators,
} from '@nestjs/common';
import { ApiExcludeController } from '@nestjs/swagger';
import type { NextFunction, Response } from 'express';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import {
  SuperAdministratorAssetQueryDto,
  SuperAdministratorDateDto,
} from 'src/gallery/dtos/super-administrator.dto.js';
import { SuperAdministratorService } from 'src/gallery/services/super-administrator.service.js';
import { Auth, Authenticated } from 'src/middleware/auth.guard.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { sendFile } from 'src/utils/file.js';
import { UUIDParamDto } from 'src/validation.js';

const SuperAdministrationRoute = () =>
  applyDecorators(Authenticated({ admin: true }), Header('Cache-Control', 'private, no-store'));
const CONTEXT_HEADER = 'x-gallery-super-admin-context';

// Super-administration is a Gallery web workflow. Its internal endpoints are excluded from generated client contracts.
@ApiExcludeController()
@Controller('gallery/super-administration')
export class SuperAdministratorController {
  constructor(
    private service: SuperAdministratorService,
    private logger: LoggingRepository,
  ) {}

  @Get('status')
  @SuperAdministrationRoute()
  status(@Auth() auth: AuthDto) {
    return this.service.status(auth);
  }

  @Post('context')
  @HttpCode(HttpStatus.OK)
  @SuperAdministrationRoute()
  enter(@Auth() auth: AuthDto, @Headers('x-gallery-super-admin-key') key?: string) {
    return this.service.enter(auth, key);
  }

  @Delete('context')
  @HttpCode(HttpStatus.NO_CONTENT)
  @SuperAdministrationRoute()
  exit(@Auth() auth: AuthDto, @Headers(CONTEXT_HEADER) token?: string) {
    return this.service.exit(auth, token);
  }

  @Get('photos')
  @SuperAdministrationRoute()
  list(
    @Auth() auth: AuthDto,
    @Headers(CONTEXT_HEADER) token: string | undefined,
    @Query() query: SuperAdministratorAssetQueryDto,
  ) {
    return this.service.list(auth, token, query);
  }

  @Get('photos/:id/thumbnail')
  @SuperAdministrationRoute()
  async thumbnail(
    @Auth() auth: AuthDto,
    @Headers(CONTEXT_HEADER) token: string | undefined,
    @Param() { id }: UUIDParamDto,
    @Res() res: Response,
    @Next() next: NextFunction,
  ) {
    res.setHeader('Cache-Control', 'private, no-store');
    await sendFile(res, next, () => this.service.thumbnail(auth, token, id), this.logger);
  }

  @Get('roles')
  @SuperAdministrationRoute()
  listRoles(@Auth() auth: AuthDto, @Headers(CONTEXT_HEADER) token: string | undefined) {
    return this.service.listRoles(auth, token);
  }

  @Put('roles/:id')
  @SuperAdministrationRoute()
  grant(@Auth() auth: AuthDto, @Headers(CONTEXT_HEADER) token: string | undefined, @Param() { id }: UUIDParamDto) {
    return this.service.grant(auth, token, id);
  }

  @Delete('roles/:id')
  @SuperAdministrationRoute()
  revoke(@Auth() auth: AuthDto, @Headers(CONTEXT_HEADER) token: string | undefined, @Param() { id }: UUIDParamDto) {
    return this.service.revoke(auth, token, id);
  }

  @Put('photos/:id/date')
  @SuperAdministrationRoute()
  updateDate(
    @Auth() auth: AuthDto,
    @Headers(CONTEXT_HEADER) token: string | undefined,
    @Param() { id }: UUIDParamDto,
    @Body() dto: SuperAdministratorDateDto,
  ) {
    return this.service.updateDate(auth, token, id, dto);
  }
}
