import { Controller, HttpException, HttpStatus, Post, Query, Req, Res } from '@nestjs/common';
import { ApiBody, ApiConsumes, ApiHeader, ApiResponse, ApiTags } from '@nestjs/swagger';
import { type Request, type Response } from 'express';
import { Endpoint, HistoryBuilder } from 'src/decorators.js';
import { AssetMediaResponseDto, AssetMediaStatus } from 'src/dtos/asset-media-response.dto.js';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import { ApiTag, ImmichHeader, Permission, RouteKey } from 'src/enum.js';
import { AssetRawUploadDto, RawUploadHeader } from 'src/gallery/dtos/raw-upload.dto.js';
import { GalleryRawUploadService } from 'src/gallery/services/raw-upload.service.js';
import { Auth, Authenticated } from 'src/middleware/auth.guard.js';

// A literal `POST /assets/raw`; upstream has no `POST /assets/:id` it could shadow.
@ApiTags(ApiTag.Assets)
@Controller(RouteKey.Asset)
export class GalleryRawUploadController {
  constructor(private service: GalleryRawUploadService) {}

  @Post('raw')
  @Authenticated({ permission: Permission.AssetUpload, sharedLink: true })
  @ApiConsumes('application/octet-stream')
  @ApiHeader({
    name: ImmichHeader.Checksum,
    description: 'sha1 checksum of the body. A known one is answered as a duplicate before the body is read',
    required: false,
  })
  @ApiBody({ description: 'The file itself', schema: { type: 'string', format: 'binary' } })
  @ApiResponse({ status: 200, description: 'Asset is a duplicate', type: AssetMediaResponseDto })
  @ApiResponse({ status: 201, description: 'Asset uploaded successfully', type: AssetMediaResponseDto })
  @Endpoint({
    summary: 'Upload an asset as the request body',
    description:
      'Uploads a new asset whose bytes are the whole request body, for clients that cannot send a form (the iOS upload extension). The form fields of the upload endpoint are query parameters. Same permission, checks and answers as the upload endpoint; the answer is also in the headers x-gallery-asset-id, x-gallery-asset-status and x-gallery-checksum (hex), and a refusal says why in x-gallery-upload-error. Declared by the server feature rawUpload.',
    history: new HistoryBuilder().added('v2').beta('v2'),
  })
  async uploadRawAsset(
    @Auth() auth: AuthDto,
    @Query() dto: AssetRawUploadDto,
    @Req() request: Request,
    @Res({ passthrough: true }) res: Response,
  ): Promise<AssetMediaResponseDto> {
    try {
      const { id, status, checksum } = await this.service.upload(auth, dto, request);
      res.setHeader(RawUploadHeader.AssetId, id);
      res.setHeader(RawUploadHeader.Status, status);
      if (checksum) {
        res.setHeader(RawUploadHeader.Checksum, checksum);
      }
      res.status(status === AssetMediaStatus.DUPLICATE ? HttpStatus.OK : HttpStatus.CREATED);
      return { id, status };
    } catch (error) {
      res.setHeader(RawUploadHeader.Error, headerText(error));
      throw error;
    }
  }
}

/** A header holds one line of visible ASCII. */
const headerText = (error: unknown) => {
  const message = error instanceof HttpException ? error.message : 'Upload failed';
  return message.replaceAll(/[^ -~]/g, '?').slice(0, 200);
};
