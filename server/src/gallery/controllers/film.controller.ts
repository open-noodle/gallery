import { Body, Controller, Get, HttpCode, HttpStatus, Post, UploadedFiles, UseInterceptors } from '@nestjs/common';
import { FileFieldsInterceptor } from '@nestjs/platform-express';
import { ApiBody, ApiConsumes, ApiTags } from '@nestjs/swagger';
import { Endpoint, HistoryBuilder } from 'src/decorators.js';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import { ApiTag, Permission } from 'src/enum.js';
import { FilmCreateDto, FilmFieldName, FilmResponseDto } from 'src/gallery/dtos/film.dto.js';
import { FilmService, MAX_FILM_FILE, type FilmFiles } from 'src/gallery/services/film.service.js';
import { Auth, Authenticated } from 'src/middleware/auth.guard.js';

const history = () => new HistoryBuilder().added('v4').beta('v4');

@ApiTags(ApiTag.Assets)
@Controller('films')
export class FilmController {
  constructor(private service: FilmService) {}

  @Post()
  @Authenticated({ permission: Permission.AssetUpload })
  @HttpCode(HttpStatus.ACCEPTED)
  @UseInterceptors(
    FileFieldsInterceptor(
      [
        { name: FilmFieldName.Music, maxCount: 1 },
        { name: FilmFieldName.Title, maxCount: 1 },
      ],
      { limits: { fileSize: MAX_FILM_FILE } },
    ),
  )
  @ApiConsumes('multipart/form-data')
  @ApiBody({ description: 'What the film is made of', type: FilmCreateDto })
  @Endpoint({
    summary: 'Make a film',
    description:
      'Makes a video of photos, with music and a title, and adds it to your library. It is made in the background: ask for your films to see when it is ready. Needs asset.download for the photos too.',
    history: history(),
  })
  createFilm(
    @Auth() auth: AuthDto,
    @Body() dto: FilmCreateDto,
    @UploadedFiles() files: FilmFiles,
  ): Promise<FilmResponseDto> {
    return this.service.create(auth, dto, files ?? {});
  }

  @Get()
  @Authenticated({ permission: Permission.AssetRead })
  @Endpoint({
    summary: 'Retrieve films',
    description: 'The films you asked for in the last days and how far they are, the newest first.',
    history: history(),
  })
  getFilms(@Auth() auth: AuthDto): Promise<FilmResponseDto[]> {
    return this.service.getAll(auth);
  }
}
