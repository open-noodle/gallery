import { HttpException, NotFoundException, StreamableFile } from '@nestjs/common';
import { NextFunction, Response } from 'express';
import { AsyncLocalStorage } from 'node:async_hooks';
import { access, constants } from 'node:fs/promises';
import { basename, extname, resolve } from 'node:path';
import { Readable } from 'node:stream';
import { promisify } from 'node:util';
import sanitize from 'sanitize-filename';
import { CacheControl } from 'src/enum.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { ImmichReadStream } from 'src/repositories/storage.repository.js';
import { onRouteError } from 'src/utils/logger.js';

export function getFileNameWithoutExtension(path: string): string {
  return basename(path, getFilenameExtension(path));
}

export function getFilenameExtension(path: string) {
  const extension = extname(path);
  if (!extension && path.startsWith('.') && !path.includes('.', 1)) {
    return path;
  }
  return extension;
}

type DownloadAsset = { originalPath: string; originalFileName: string; editedPath?: string | null };

export function getDownloadFile(
  { originalPath, originalFileName, editedPath }: DownloadAsset,
  { storageTemplate }: { storageTemplate: { enabled: boolean } },
) {
  const path = editedPath ?? originalPath;
  const libraryFileName = storageTemplate.enabled ? originalPath : originalFileName;
  const name = sanitize(getFileNameWithoutExtension(libraryFileName)) || 'unnamed';
  return { path, name, extension: getFilenameExtension(path) };
}

export function getLivePhotoMotionFilename(stillName: string, motionName: string) {
  return getFileNameWithoutExtension(stillName) + getFilenameExtension(motionName);
}

export type ContentDisposition = 'inline' | 'attachment';

// RFC 8187 ext-value: encodeURIComponent leaves ' ( ) * unescaped, but they are not attr-chars.
// Backblaze B2 cannot serve a presigned URL whose response-content-disposition contains them.
const encodeRfc8187 = (value: string): string =>
  encodeURIComponent(value).replaceAll(/['()*]/g, (char) => `%${char.codePointAt(0)!.toString(16).toUpperCase()}`);

export const getContentDispositionHeader = (disposition: ContentDisposition, fileName: string): string => {
  return `${disposition}; filename*=UTF-8''${encodeRfc8187(fileName)}`;
};

export class ImmichFileResponse {
  public readonly path!: string;
  public readonly contentType!: string;
  public readonly cacheControl!: CacheControl;
  public readonly fileName?: string;
  public readonly disposition?: ContentDisposition;

  constructor(response: ImmichFileResponse) {
    Object.assign(this, response);
  }
}

export class ImmichRedirectResponse {
  public readonly url!: string;
  public readonly cacheControl!: CacheControl;

  constructor(response: ImmichRedirectResponse) {
    Object.assign(this, response);
  }
}

export class ImmichStreamResponse {
  public readonly stream!: Readable;
  public readonly contentType!: string;
  /** Byte count of `stream` — the partial length when `contentRange` is set, the full object otherwise. */
  public readonly length?: number;
  /** Set only for a partial read (e.g. `bytes 0-1023/1048576`); turns the response into a 206. */
  public readonly contentRange?: string;
  /** Whether this endpoint forwards the client's `Range` header, i.e. whether `Accept-Ranges` is truthful. */
  public readonly acceptsRanges?: boolean;
  public readonly cacheControl!: CacheControl;
  public readonly fileName?: string;
  public readonly disposition?: ContentDisposition;

  constructor(response: ImmichStreamResponse) {
    Object.assign(this, response);
  }
}

export type ImmichMediaResponse = ImmichFileResponse | ImmichRedirectResponse | ImmichStreamResponse;

type SendFile = Parameters<Response['sendFile']>;
type SendFileOptions = SendFile[1];

const cacheControlHeaders: Record<CacheControl, string | null> = {
  [CacheControl.PrivateWithCache]:
    'private, max-age=86400, no-transform, stale-while-revalidate=2592000, stale-if-error=2592000',
  [CacheControl.PrivateWithoutCache]: 'private, no-cache, no-transform',
  [CacheControl.None]: null, // falsy value to prevent adding Cache-Control header
};

// The signal sendFile aborts when its response closes, for the handler it runs: services pass it
// to storage backends so a read opened for the response lives no longer than the response does.
// Outside sendFile it is undefined, and whoever consumes a served stream must destroy it.
const responseSignal = new AsyncLocalStorage<AbortSignal>();
export const getResponseSignal = () => responseSignal.getStore();

export const sendFile = async (
  res: Response,
  next: NextFunction,
  handler: () => Promise<ImmichMediaResponse> | ImmichMediaResponse,
  logger: LoggingRepository,
): Promise<void> => {
  // promisified version of 'res.sendFile' for cleaner async handling
  const _sendFile = (path: string, options: SendFileOptions) =>
    promisify<string, SendFileOptions>(res.sendFile).bind(res)(path, options);

  const responseClosed = new AbortController();
  res.once('close', () => responseClosed.abort());

  try {
    const file = await responseSignal.run(responseClosed.signal, handler);

    if (file instanceof ImmichRedirectResponse) {
      let parsed: URL;
      try {
        parsed = new URL(file.url);
      } catch {
        throw new HttpException('Invalid redirect URL', 500);
      }

      if (parsed.protocol !== 'https:' && parsed.protocol !== 'http:') {
        throw new HttpException('Invalid redirect URL protocol', 500);
      }

      const cacheControlHeader = cacheControlHeaders[file.cacheControl];
      if (cacheControlHeader) {
        res.set('Cache-Control', cacheControlHeader);
      }
      res.redirect(file.url);
      return;
    }

    if (file instanceof ImmichStreamResponse) {
      // The client may have left while the handler was still working, so this response is
      // already closed and the 'close' listener below would never fire. Destroy the stream now.
      if (res.destroyed || res.writableEnded) {
        file.stream.destroy();
        return;
      }

      // Destroy the source when the response closes, whichever way: a client walking away
      // mid-stream (a <video> abandons a range response on every seek), a normal finish (a
      // no-op then), or a throw below before `pipe`, whose error response closes it as well.
      // `pipe` alone leaves the source open on the destination's close.
      res.once('close', () => file.stream.destroy());

      const cacheControlHeader = cacheControlHeaders[file.cacheControl];
      if (cacheControlHeader) {
        res.set('Cache-Control', cacheControlHeader);
      }
      res.header('Content-Type', file.contentType);
      // only claim range support for endpoints that actually forward the Range header —
      // advertising it while ignoring Range invites a client to resume a download and
      // append a full 200 body to its partial file
      if (file.acceptsRanges) {
        res.header('Accept-Ranges', 'bytes');
      }
      if (file.contentRange) {
        // the backend served a partial read; WebKit refuses to play <video> without a 206
        res.status(206);
        res.header('Content-Range', file.contentRange);
      }
      if (file.length !== undefined) {
        res.header('Content-Length', String(file.length));
      }
      if (file.fileName) {
        res.header('Content-Disposition', getContentDispositionHeader(file.disposition ?? 'inline', file.fileName));
      }
      file.stream.pipe(res);
      return;
    }

    // ImmichFileResponse — existing behavior
    const resolvedPath = resolve(file.path);
    if (resolvedPath !== file.path) {
      throw new HttpException('Invalid file path', 400);
    }
    await access(resolvedPath, constants.R_OK);

    const cacheControlHeader = cacheControlHeaders[file.cacheControl];
    if (cacheControlHeader) {
      res.header('Cache-Control', cacheControlHeader);
    }

    res.header('Content-Type', file.contentType);
    if (file.fileName) {
      res.header('Content-Disposition', getContentDispositionHeader(file.disposition ?? 'inline', file.fileName));
    }

    return await _sendFile(resolvedPath, { root: '/', dotfiles: 'allow' });
  } catch (error: Error | any) {
    // a backend read aborted because the client left: nothing to answer, nothing to report
    if (responseClosed.signal.aborted && error?.name === 'AbortError') {
      return;
    }
    const { canWrite } = onRouteError(undefined, res, error, logger, 'Unable to send file');
    if (canWrite) {
      // gallery-fork: preserve HttpException status codes. Upstream #28843 masks
      // every sendFile error as 404, but the fork's shared-space access matrix
      // relies on 401 < 403 < 404 ordering for files served via sendFile (e.g.
      // person thumbnails), so a ForbiddenException must stay 403, not become 404.
      if (error instanceof HttpException) {
        next(error);
      } else {
        next(new NotFoundException());
      }
    }
  }
};

export const asStreamableFile = ({ stream, type, disposition, length }: ImmichReadStream) => {
  return new StreamableFile(stream, { type, disposition, length });
};
