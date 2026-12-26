import { Body, Controller, Delete, Get, HttpCode, HttpStatus, Next, Param, Post, Put, Req, Res } from '@nestjs/common';
import { ApiTags } from '@nestjs/swagger';
import { type NextFunction, type Request, type Response } from 'express';
import { Endpoint, HistoryBuilder } from 'src/decorators.js';
import { AssetEditableDto, AssetEditableResponseDto, AssetFavoriteUpdateDto } from 'src/dtos/asset.dto.js';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import { ApiTag, Permission, RouteKey } from 'src/enum.js';
import { AssetSpacesDto, AssetSpacesResponseDto } from 'src/gallery/dtos/asset-spaces.dto.js';
import { AssetEditCopyDto, AssetEditCopyResponseDto } from 'src/gallery/dtos/edit-copy.dto.js';
import { AssetImageAdjustDto, AssetImageAdjustResponseDto } from 'src/gallery/dtos/image-adjust.dto.js';
import { AssetMarkupDto, AssetMarkupFacesResponseDto, AssetMarkupResponseDto } from 'src/gallery/dtos/markup.dto.js';
import { SpatialSceneOfferDto } from 'src/gallery/dtos/spatial-scene.dto.js';
import { AssetVideoTrimDto, AssetVideoTrimResponseDto } from 'src/gallery/dtos/video-trim.dto.js';
import { DataSaverVideoService } from 'src/gallery/services/data-saver-video.service.js';
import { EditCopyService } from 'src/gallery/services/edit-copy.service.js';
import { GalleryAssetService } from 'src/gallery/services/gallery-asset.service.js';
import { SpatialSceneService } from 'src/gallery/services/spatial-scene.service.js';
import { Auth, Authenticated, FileResponse } from 'src/middleware/auth.guard.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { sendFile } from 'src/utils/file.js';
import { UUIDParamDto } from 'src/validation.js';

// Mounted before AssetController (see src/gallery/index.ts), so the literal `PUT /assets/favorites` matches before
// its `PUT /assets/:id`, which would otherwise reject "favorites" as an invalid uuid (#763).
@ApiTags(ApiTag.Assets)
@Controller(RouteKey.Asset)
export class GalleryAssetController {
  constructor(
    private service: GalleryAssetService,
    private spatialScene: SpatialSceneService,
    private dataSaverVideo: DataSaverVideoService,
    private editCopy: EditCopyService,
    private logger: LoggingRepository,
  ) {}

  @Get(':id/depth')
  @FileResponse()
  @Authenticated({ permission: Permission.AssetView, sharedLink: true })
  @Endpoint({
    summary: 'View the depth map of a photo',
    description:
      'Returns the Spatial Scene depth map of a photo: an 8-bit greyscale PNG, normalised per photo, brighter is nearer. Responds 404 when the photo has none.',
    history: new HistoryBuilder().added('v1').beta('v1'),
  })
  async viewAssetDepth(
    @Auth() auth: AuthDto,
    @Param() { id }: UUIDParamDto,
    @Res() res: Response,
    @Next() next: NextFunction,
  ) {
    await sendFile(res, next, () => this.spatialScene.getDepthMap(auth, id), this.logger);
  }

  @Post(':id/depth')
  @Authenticated({ permission: Permission.JobCreate })
  @HttpCode(HttpStatus.NO_CONTENT)
  @Endpoint({
    summary: 'Refresh the depth map of a photo',
    description:
      'Queues a new Spatial Scene depth map for a photo, replacing any earlier one. Needs edit access to the photo. Responds 400 when Spatial Scene is disabled or the asset is not a photo it processes.',
    history: new HistoryBuilder().added('v1').beta('v1'),
  })
  refreshAssetDepth(@Auth() auth: AuthDto, @Param() { id }: UUIDParamDto): Promise<void> {
    return this.spatialScene.refreshDepthMap(auth, id);
  }

  @Put(':id/spatial-scene')
  @Authenticated({ permission: Permission.AssetUpdate })
  @HttpCode(HttpStatus.NO_CONTENT)
  @Endpoint({
    summary: 'Choose whether Spatial Scene is offered on a photo',
    description:
      'Offers Spatial Scene on a photo, or stops offering it, whatever the admin offer mode and thresholds decide; null returns the photo to that automatic choice. Applies to everyone who can view the photo. Offering it on a photo without a depth map queues one. Needs edit access to the photo.',
    history: new HistoryBuilder().added('v1').beta('v1'),
  })
  updateAssetSpatialScene(
    @Auth() auth: AuthDto,
    @Param() { id }: UUIDParamDto,
    @Body() dto: SpatialSceneOfferDto,
  ): Promise<void> {
    return this.spatialScene.setOffer(auth, id, dto);
  }

  @Get(':id/video/data-saver')
  @FileResponse()
  @Authenticated({ permission: Permission.AssetView, sharedLink: true })
  @Endpoint({
    summary: 'Play the Data Saver copy of a video',
    description:
      'Streams the small Data Saver copy of a video, made for playback on mobile data. Without one, streams what /assets/{id}/video/playback does. Supports byte range requests.',
    history: new HistoryBuilder().added('v1').beta('v1'),
  })
  async playAssetVideoDataSaver(
    @Auth() auth: AuthDto,
    @Param() { id }: UUIDParamDto,
    @Req() req: Request,
    @Res() res: Response,
    @Next() next: NextFunction,
  ) {
    // see AssetMediaController.playAssetVideo: @Headers() would leak a required `range` param into the OpenAPI spec
    await sendFile(
      res,
      next,
      () => this.dataSaverVideo.playbackDataSaverVideo(auth, id, req.headers.range),
      this.logger,
    );
  }

  @Post('editable')
  @Authenticated({ permission: Permission.AssetRead })
  @HttpCode(HttpStatus.OK)
  @Endpoint({
    summary: 'Resolve which of the given assets the caller may edit',
    description:
      'Returns the subset of the requested asset IDs the caller is allowed to edit — owned assets, plus assets belonging to a member of a space where the caller is Owner or Editor.',
    history: new HistoryBuilder().added('v2').stable('v2'),
  })
  getEditableAssets(@Auth() auth: AuthDto, @Body() dto: AssetEditableDto): Promise<AssetEditableResponseDto> {
    return this.service.getEditable(auth, dto);
  }

  @Post('spaces')
  @Authenticated({ permission: Permission.AssetRead })
  @HttpCode(HttpStatus.OK)
  @Endpoint({
    summary: "Resolve which of the caller's spaces show the given assets",
    description:
      "For each given asset the caller can read, the IDs of the caller's spaces that show it by any path: added " +
      'to the space, in an album linked to it, or in a library linked to it, hidden from the timeline or not. ' +
      'Assets in none of them are left out, and hidden, locked and trashed assets are in none.',
    history: new HistoryBuilder().added('v1').beta('v1'),
  })
  getAssetSpaces(@Auth() auth: AuthDto, @Body() dto: AssetSpacesDto): Promise<AssetSpacesResponseDto> {
    return this.service.getSpaces(auth, dto);
  }

  @Put('favorites')
  @Authenticated({ permission: Permission.AssetRead })
  @HttpCode(HttpStatus.NO_CONTENT)
  @Endpoint({
    summary: 'Set favorite state for the requesting user',
    description:
      'Favorites are per-user. Requires only read access to the assets; a space viewer may favorite an asset ' +
      'they do not own. Never affects any other user.',
    history: new HistoryBuilder().added('v1').beta('v1'),
  })
  updateAssetFavorites(@Auth() auth: AuthDto, @Body() dto: AssetFavoriteUpdateDto): Promise<void> {
    return this.service.updateFavorites(auth, dto);
  }

  @Get(':id/trim')
  @Authenticated({ permission: Permission.AssetEditGet })
  @Endpoint({
    summary: 'Retrieve the trim of a video',
    description:
      'Returns the kept part of a trimmed video and the length of the original. Responds 404 when the video is not trimmed.',
    history: new HistoryBuilder().added('v1').beta('v1'),
  })
  getAssetTrim(@Auth() auth: AuthDto, @Param() { id }: UUIDParamDto): Promise<AssetVideoTrimResponseDto> {
    return this.service.getTrim(auth, id);
  }

  @Put(':id/trim')
  @Authenticated({ permission: Permission.AssetEditCreate })
  @Endpoint({
    summary: 'Trim a video',
    description:
      'Keeps only the part of the video between startTime and endTime, replacing any earlier trim. The full range removes an earlier trim. The original file is not changed.',
    history: new HistoryBuilder().added('v1').beta('v1'),
  })
  updateAssetTrim(
    @Auth() auth: AuthDto,
    @Param() { id }: UUIDParamDto,
    @Body() dto: AssetVideoTrimDto,
  ): Promise<AssetVideoTrimResponseDto> {
    return this.service.setTrim(auth, id, dto);
  }

  @Delete(':id/trim')
  @Authenticated({ permission: Permission.AssetEditDelete })
  @HttpCode(HttpStatus.NO_CONTENT)
  @Endpoint({
    summary: 'Remove the trim of a video',
    description: 'Restores the full-length video.',
    history: new HistoryBuilder().added('v1').beta('v1'),
  })
  removeAssetTrim(@Auth() auth: AuthDto, @Param() { id }: UUIDParamDto): Promise<void> {
    return this.service.removeTrim(auth, id);
  }

  @Post(':id/edits/copy')
  @Authenticated({ permission: Permission.AssetEditCreate })
  @Endpoint({
    summary: 'Save an edited copy of an image',
    description:
      'Renders the image with the given edits into a new photo of the requesting user, with the date, place and description of the original, and stacks it under the original when both belong to them. The original and its own edits do not change. Needs edit access to the image and permission to upload.',
    history: new HistoryBuilder().added('v1').beta('v1'),
  })
  createAssetEditCopy(
    @Auth() auth: AuthDto,
    @Param() { id }: UUIDParamDto,
    @Body() dto: AssetEditCopyDto,
  ): Promise<AssetEditCopyResponseDto> {
    return this.editCopy.create(auth, id, dto);
  }

  @Get(':id/adjust')
  @Authenticated({ permission: Permission.AssetEditGet })
  @Endpoint({
    summary: 'Retrieve the colour adjustment of an image',
    description: 'Returns the exposure, contrast, saturation and invert applied to the image; all zero when none is.',
    history: new HistoryBuilder().added('v1').beta('v1'),
  })
  getAssetAdjust(@Auth() auth: AuthDto, @Param() { id }: UUIDParamDto): Promise<AssetImageAdjustResponseDto> {
    return this.service.getAdjust(auth, id);
  }

  @Put(':id/adjust')
  @Authenticated({ permission: Permission.AssetEditCreate })
  @Endpoint({
    summary: 'Adjust the colours of an image',
    description:
      'Sets the exposure, contrast, saturation and invert applied after any crop, rotate or mirror, replacing an earlier adjustment. All-neutral values remove it. The original file is not changed.',
    history: new HistoryBuilder().added('v1').beta('v1'),
  })
  updateAssetAdjust(
    @Auth() auth: AuthDto,
    @Param() { id }: UUIDParamDto,
    @Body() dto: AssetImageAdjustDto,
  ): Promise<AssetImageAdjustResponseDto> {
    return this.service.setAdjust(auth, id, dto);
  }

  @Get(':id/adjust/depth')
  @FileResponse()
  @Authenticated({ permission: Permission.AssetEditCreate })
  @Endpoint({
    summary: 'Retrieve the depth map for portrait adjustments',
    description:
      'Returns a depth map of the photo without its edits, which a portrait blur or light is drawn by: an 8-bit greyscale PNG, normalised per photo, brighter is nearer. Made on the first request, which may take some seconds. Needs edit access to the photo. Responds 400 when it has none yet and Spatial Scene is disabled.',
    history: new HistoryBuilder().added('v1').beta('v1'),
  })
  async getAssetAdjustDepth(
    @Auth() auth: AuthDto,
    @Param() { id }: UUIDParamDto,
    @Res() res: Response,
    @Next() next: NextFunction,
  ) {
    await sendFile(res, next, () => this.service.getAdjustDepth(auth, id), this.logger);
  }

  @Get(':id/markup')
  @Authenticated({ permission: Permission.AssetEditGet })
  @Endpoint({
    summary: 'Retrieve what is drawn on an image',
    description: 'Returns the lines, shapes, texts and magnifiers drawn on the image; none when there are none.',
    history: new HistoryBuilder().added('v1').beta('v1'),
  })
  getAssetMarkup(@Auth() auth: AuthDto, @Param() { id }: UUIDParamDto): Promise<AssetMarkupResponseDto> {
    return this.service.getMarkup(auth, id);
  }

  @Get(':id/markup/faces')
  @Authenticated({ permission: Permission.AssetEditCreate })
  @Endpoint({
    summary: 'Find the eyes in an image',
    description:
      'Returns where the eyes of every face are, for a lens to sit on. Nothing is kept. Needs edit access to the photo. Finds no faces while facial recognition is disabled.',
    history: new HistoryBuilder().added('v1').beta('v1'),
  })
  getAssetMarkupFaces(@Auth() auth: AuthDto, @Param() { id }: UUIDParamDto): Promise<AssetMarkupFacesResponseDto> {
    return this.service.getMarkupFaces(auth, id);
  }

  @Put(':id/markup')
  @Authenticated({ permission: Permission.AssetEditCreate })
  @Endpoint({
    summary: 'Draw on an image',
    description:
      'Sets what is drawn on the image, over its crop, turns and colours, replacing an earlier drawing. The client sends the marks, to change them later, and pictures of them, which the server puts on the image. No marks remove the drawing. The original file is not changed.',
    history: new HistoryBuilder().added('v1').beta('v1'),
  })
  updateAssetMarkup(
    @Auth() auth: AuthDto,
    @Param() { id }: UUIDParamDto,
    @Body() dto: AssetMarkupDto,
  ): Promise<AssetMarkupResponseDto> {
    return this.service.setMarkup(auth, id, dto);
  }

  @Delete(':id/markup')
  @Authenticated({ permission: Permission.AssetEditDelete })
  @HttpCode(HttpStatus.NO_CONTENT)
  @Endpoint({
    summary: 'Remove what is drawn on an image',
    description: 'Removes the drawing; any crop, rotate, mirror or colour adjustment stays.',
    history: new HistoryBuilder().added('v1').beta('v1'),
  })
  removeAssetMarkup(@Auth() auth: AuthDto, @Param() { id }: UUIDParamDto): Promise<void> {
    return this.service.removeMarkup(auth, id);
  }

  @Delete(':id/adjust')
  @Authenticated({ permission: Permission.AssetEditDelete })
  @HttpCode(HttpStatus.NO_CONTENT)
  @Endpoint({
    summary: 'Remove the colour adjustment of an image',
    description: 'Restores the image colours; any crop, rotate or mirror stays.',
    history: new HistoryBuilder().added('v1').beta('v1'),
  })
  removeAssetAdjust(@Auth() auth: AuthDto, @Param() { id }: UUIDParamDto): Promise<void> {
    return this.service.removeAdjust(auth, id);
  }
}
