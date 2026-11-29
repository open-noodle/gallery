import {
  BadRequestException,
  Body,
  Controller,
  Delete,
  Get,
  HttpCode,
  HttpStatus,
  Param,
  Post,
  Put,
  Query,
  Res,
  UploadedFile,
  UseInterceptors,
} from '@nestjs/common';
import { FileInterceptor } from '@nestjs/platform-express';
import { ApiBody, ApiConsumes, ApiTags } from '@nestjs/swagger';
import type { Response } from 'express';
import { memoryStorage } from 'multer';
import { Endpoint, HistoryBuilder } from 'src/decorators.js';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import { ApiTag } from 'src/enum.js';
import {
  FamilySelfResponseDto,
  FamilySelfUpdateDto,
  FamilyTreeCandidatesQueryDto,
  FamilyTreeChangeParamDto,
  FamilyTreeChangeResponseDto,
  FamilyTreeChangesDto,
  FamilyTreeCreateDto,
  FamilyTreeListQueryDto,
  FamilyTreeMatchDto,
  FamilyTreeMemberParamDto,
  FamilyTreePeopleQueryDto,
  FamilyTreePersonResponseDto,
  FamilyTreePortraitQueryDto,
  FamilyTreePortraitUploadDto,
  FamilyTreeResponseDto,
  FamilyTreeSpaceCountQueryDto,
  FamilyTreeSpaceCountResponseDto,
  FamilyTreeSpaceParamDto,
  FamilyTreeSummaryResponseDto,
  FamilyTreeUpdateDto,
  FamilyTreeUserParamDto,
  FamilyTreeUserShareDto,
} from 'src/gallery/dtos/family-tree.dto.js';
import { FamilyTreeService } from 'src/gallery/services/family-tree.service.js';
import { Auth, Authenticated } from 'src/middleware/auth.guard.js';
import { UUIDParamDto } from 'src/validation.js';

export const PORTRAIT_UPLOAD_LIMIT = 10 * 1024 * 1024;

const endpoint = (summary: string, description: string) =>
  Endpoint({ summary, description, history: new HistoryBuilder().added('v5.12.0').alpha('v5.12.0') });

// No `permission`: an API key needs `all`, so family trees add no value to the upstream Permission enum. The role on
// the tree is checked by the service on every call.
@ApiTags(ApiTag.FamilyTrees)
@Controller('family-trees')
export class FamilyTreeController {
  constructor(private service: FamilyTreeService) {}

  @Get()
  @Authenticated()
  @endpoint('List family trees', 'Return the family trees you can open, optionally only those shared into a space.')
  getFamilyTrees(@Auth() auth: AuthDto, @Query() dto: FamilyTreeListQueryDto): Promise<FamilyTreeSummaryResponseDto[]> {
    return this.service.list(auth, dto);
  }

  @Post()
  @Authenticated()
  @endpoint('Create a family tree', 'Create an empty family tree, optionally shared into a space.')
  createFamilyTree(@Auth() auth: AuthDto, @Body() dto: FamilyTreeCreateDto): Promise<FamilyTreeResponseDto> {
    return this.service.create(auth, dto);
  }

  // Literal routes before `:id`.
  @Get('space-count')
  @Authenticated()
  @endpoint('Count family trees in a space', 'Return how many family trees are shared into a space you belong to.')
  getFamilyTreeSpaceCount(
    @Auth() auth: AuthDto,
    @Query() { spaceId }: FamilyTreeSpaceCountQueryDto,
  ): Promise<FamilyTreeSpaceCountResponseDto> {
    return this.service.getSpaceCount(auth, spaceId);
  }

  @Get('me')
  @Authenticated()
  @endpoint('Get the person you are', 'Return the recognised person you said you are in family trees.')
  getFamilySelf(@Auth() auth: AuthDto): Promise<FamilySelfResponseDto> {
    return this.service.getSelf(auth);
  }

  @Put('me')
  @Authenticated()
  @endpoint('Set the person you are', 'Choose which recognised person you are in family trees.')
  setFamilySelf(@Auth() auth: AuthDto, @Body() dto: FamilySelfUpdateDto): Promise<FamilySelfResponseDto> {
    return this.service.setSelf(auth, dto);
  }

  @Delete('me')
  @Authenticated()
  @HttpCode(HttpStatus.NO_CONTENT)
  @endpoint('Forget the person you are', 'Remove your choice of which recognised person you are.')
  clearFamilySelf(@Auth() auth: AuthDto): Promise<void> {
    return this.service.clearSelf(auth);
  }

  @Get(':id')
  @Authenticated()
  @endpoint('Get a family tree', 'Return everyone in a family tree and how they are related.')
  getFamilyTree(@Auth() auth: AuthDto, @Param() { id }: UUIDParamDto): Promise<FamilyTreeResponseDto> {
    return this.service.get(auth, id);
  }

  @Put(':id')
  @Authenticated()
  @endpoint('Rename a family tree', 'Rename a family tree you own.')
  updateFamilyTree(
    @Auth() auth: AuthDto,
    @Param() { id }: UUIDParamDto,
    @Body() dto: FamilyTreeUpdateDto,
  ): Promise<FamilyTreeResponseDto> {
    return this.service.update(auth, id, dto);
  }

  @Delete(':id')
  @Authenticated()
  @HttpCode(HttpStatus.NO_CONTENT)
  @endpoint('Delete a family tree', 'Delete a family tree you own.')
  deleteFamilyTree(@Auth() auth: AuthDto, @Param() { id }: UUIDParamDto): Promise<void> {
    return this.service.delete(auth, id);
  }

  @Post(':id/changes')
  @Authenticated()
  @endpoint('Change a family tree', 'Apply operations to a family tree as one change that can be undone.')
  changeFamilyTree(
    @Auth() auth: AuthDto,
    @Param() { id }: UUIDParamDto,
    @Body() dto: FamilyTreeChangesDto,
  ): Promise<FamilyTreeChangeResponseDto> {
    return this.service.change(auth, id, dto);
  }

  @Post(':id/changes/:changeId/undo')
  @Authenticated()
  @endpoint('Undo a change', 'Undo a change you made to a family tree in the last 24 hours.')
  undoFamilyTreeChange(
    @Auth() auth: AuthDto,
    @Param() { id, changeId }: FamilyTreeChangeParamDto,
  ): Promise<FamilyTreeChangeResponseDto> {
    return this.service.undo(auth, id, changeId);
  }

  @Get(':id/people')
  @Authenticated()
  @endpoint('List people to add', 'Return recognised people who are not in a family tree you can edit.')
  getFamilyTreePeople(
    @Auth() auth: AuthDto,
    @Param() { id }: UUIDParamDto,
    @Query() dto: FamilyTreePeopleQueryDto,
  ): Promise<FamilyTreePersonResponseDto[]> {
    return this.service.getPeople(auth, id, dto);
  }

  @Get(':id/candidates')
  @Authenticated()
  @endpoint('Find people in your other trees', 'Return people by name from other family trees you can edit.')
  getFamilyTreeCandidates(
    @Auth() auth: AuthDto,
    @Param() { id }: UUIDParamDto,
    @Query() dto: FamilyTreeCandidatesQueryDto,
  ): Promise<FamilyTreeMatchDto[]> {
    return this.service.getCandidates(auth, id, dto);
  }

  @Put(':id/users/:userId')
  @Authenticated()
  @endpoint('Share with a user', 'Share a family tree you own with a user, or change their role.')
  shareFamilyTreeWithUser(
    @Auth() auth: AuthDto,
    @Param() { id, userId }: FamilyTreeUserParamDto,
    @Body() dto: FamilyTreeUserShareDto,
  ): Promise<FamilyTreeResponseDto> {
    return this.service.shareWithUser(auth, id, userId, dto);
  }

  @Delete(':id/users/:userId')
  @Authenticated()
  @HttpCode(HttpStatus.NO_CONTENT)
  @endpoint('Stop sharing with a user', 'Remove a direct share, or leave a family tree shared with you.')
  unshareFamilyTreeWithUser(@Auth() auth: AuthDto, @Param() { id, userId }: FamilyTreeUserParamDto): Promise<void> {
    return this.service.unshareWithUser(auth, id, userId);
  }

  @Put(':id/spaces/:spaceId')
  @Authenticated()
  @endpoint('Share into a space', 'Share a family tree you own into a space you can edit.')
  linkFamilyTreeToSpace(
    @Auth() auth: AuthDto,
    @Param() { id, spaceId }: FamilyTreeSpaceParamDto,
  ): Promise<FamilyTreeResponseDto> {
    return this.service.linkSpace(auth, id, spaceId);
  }

  @Delete(':id/spaces/:spaceId')
  @Authenticated()
  @HttpCode(HttpStatus.NO_CONTENT)
  @endpoint('Unlink from a space', 'Remove a family tree from a space. The tree is kept.')
  unlinkFamilyTreeFromSpace(@Auth() auth: AuthDto, @Param() { id, spaceId }: FamilyTreeSpaceParamDto): Promise<void> {
    return this.service.unlinkSpace(auth, id, spaceId);
  }

  @Get(':id/members/:memberId/portrait')
  @Authenticated()
  @endpoint('Get a portrait', 'Return the uploaded portrait of a person in a family tree.')
  async getFamilyMemberPortrait(
    @Auth() auth: AuthDto,
    @Param() { id, memberId }: FamilyTreeMemberParamDto,
    @Res() response: Response,
  ): Promise<void> {
    const portrait = await this.service.getPortrait(auth, id, memberId);
    response
      .set({
        'Content-Type': portrait.contentType,
        'Cache-Control': 'private, no-cache',
        ETag: `"${portrait.checksum}"`,
        'X-Content-Type-Options': 'nosniff',
      })
      .send(portrait.data);
  }

  @Put(':id/members/:memberId/portrait')
  @Authenticated()
  @UseInterceptors(
    FileInterceptor('file', {
      storage: memoryStorage(),
      limits: { fileSize: PORTRAIT_UPLOAD_LIMIT, files: 1, fields: 0 },
    }),
  )
  @ApiConsumes('multipart/form-data')
  @ApiBody({ type: FamilyTreePortraitUploadDto })
  @endpoint('Upload a portrait', 'Upload a portrait for a person in a family tree you can edit.')
  uploadFamilyMemberPortrait(
    @Auth() auth: AuthDto,
    @Param() { id, memberId }: FamilyTreeMemberParamDto,
    @Query() { version }: FamilyTreePortraitQueryDto,
    @UploadedFile() file?: Express.Multer.File,
  ): Promise<FamilyTreeChangeResponseDto> {
    if (!file) {
      throw new BadRequestException('file is required');
    }
    return this.service.setPortrait(auth, id, memberId, version, file.buffer);
  }

  @Delete(':id/members/:memberId/portrait')
  @Authenticated()
  @endpoint('Remove a portrait', 'Remove the uploaded portrait of a person in a family tree you can edit.')
  deleteFamilyMemberPortrait(
    @Auth() auth: AuthDto,
    @Param() { id, memberId }: FamilyTreeMemberParamDto,
    @Query() { version }: FamilyTreePortraitQueryDto,
  ): Promise<FamilyTreeChangeResponseDto> {
    return this.service.deletePortrait(auth, id, memberId, version);
  }
}
