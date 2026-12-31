import { IncomingHttpHeaders } from 'node:http';
import type { SemVer } from 'semver';
import { immichVersion, serverVersion } from 'src/constants.js';
import type { AuthDto } from 'src/dtos/auth.dto.js';

/** Sent by the Gallery web, mobile and CLI clients on every request; the value is the client version. */
export const GALLERY_APP_HEADER = 'x-gallery-app';
export const GALLERY_CLIENT_VARY = 'X-Gallery-App';

/** Socket.io room holding every stock Immich client socket; `stockClientRoom(room)` scopes it to a user/session. */
export const STOCK_CLIENT_ROOM = 'stock-immich-client';
export const stockClientRoom = (room?: string) => (room ? `${STOCK_CLIENT_ROOM}:${room}` : STOCK_CLIENT_ROOM);

/**
A Gallery client sends `x-gallery-app` (socket.io browsers cannot set headers, so the web sends it in the handshake auth
payload). Everything else, including Immich apps, the Immich CLI, third-party tools and plain browsers, is a stock
client. So are Gallery apps before 5.9.0, which do not send it: their User-Agent looks like that of an Immich 5 app.
*/
export const isGalleryClient = (headers: IncomingHttpHeaders, socketAuth?: Record<string, unknown>): boolean =>
  !!(headers[GALLERY_APP_HEADER] || socketAuth?.[GALLERY_APP_HEADER]);

/** `AuthService.authenticate`'s client class. */
export const classifyClient = (headers: IncomingHttpHeaders, auth: AuthDto): AuthDto =>
  isGalleryClient(headers) ? auth : { ...auth, stockClient: true };

/** Stock clients see the Immich version Gallery is based on, so they do not treat Gallery's 5.x as a newer server. */
export const getClientServerVersion = (headers: IncomingHttpHeaders): SemVer =>
  isGalleryClient(headers) ? serverVersion : immichVersion;

const UPSTREAM_REPOSITORY = 'https://github.com/immich-app/immich';

/** `GET /server/about` for a stock client names the Immich base, the version `GET /server/version` reports to it. */
export const forClientAbout = <T extends { version: string; versionUrl: string }>(auth: AuthDto, about: T): T => {
  if (!auth.stockClient) {
    return about;
  }
  const version = `v${immichVersion}`;
  return { ...about, version, versionUrl: `${UPSTREAM_REPOSITORY}/releases/tag/${version}` };
};

/**
`GET /server/version-check` for a stock client: Gallery releases reach Gallery clients only, as `on_new_release`
does, so the latest release a stock client sees is the Immich base it is told it runs.
*/
export const forClientVersionCheck = <T extends { releaseVersion: string | null }>(auth: AuthDto, state: T): T =>
  auth.stockClient && state.releaseVersion ? { ...state, releaseVersion: `v${immichVersion}` } : state;
