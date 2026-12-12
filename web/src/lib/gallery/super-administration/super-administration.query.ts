import { galleryAppHeader } from '#lib/gallery/client-header.ts';
import { createUrl } from '#lib/utils.ts';
import { queryOptions } from '@tanstack/svelte-query';

const previewPath = '/gallery/super-administration';

export type PreviewPhoto = {
  id: string;
  ownerId: string;
  ownerName: string;
  originalFileName: string;
  visibility: 'timeline' | 'archive' | 'hidden';
  dateTimeOriginal: string | null;
  timeZone: string | null;
  fileCreatedAt: string;
};

export class SuperAdministrationError extends Error {
  constructor(public status: number) {
    super(`Super-administration request failed (${status})`);
  }
}

type PreviewRequest = Omit<RequestInit, 'headers'> & { headers?: Record<string, string> };

const request = async (path: string, options: PreviewRequest = {}, params?: Record<string, unknown>) => {
  const response = await fetch(createUrl(previewPath + path, params), {
    ...options,
    headers: { ...galleryAppHeader, ...options.headers },
    cache: 'no-store',
    redirect: 'error',
  });
  if (!response.ok) {
    throw new SuperAdministrationError(response.status);
  }
  return response;
};

const contextHeaders = (token: string) => ({ 'x-gallery-super-admin-context': token });

const requestJson = async <T>(path: string, options: PreviewRequest, params?: Record<string, unknown>): Promise<T> => {
  const response = await request(path, options, params);
  return response.json();
};

export const getSuperAdministrationStatusQuery = (userId: string) =>
  queryOptions({
    queryKey: ['gallery-super-administration-status', userId],
    retry: false,
    staleTime: 30_000,
    async queryFn({ signal }): Promise<boolean> {
      const response = await request('/status', { signal });
      const status = (await response.json()) as { available?: boolean };
      return status.available === true;
    },
  });

export const enterSuperAdministration = (key: string) =>
  requestJson<{ token: string; expiresAt: string }>('/context', {
    method: 'POST',
    headers: { 'x-gallery-super-admin-key': key },
  });

export const exitSuperAdministration = async (token: string) => {
  await request('/context', { method: 'DELETE', headers: contextHeaders(token), keepalive: true });
};

export const listPreviewPhotos = (token: string, search: string, page: number, signal: AbortSignal) =>
  requestJson<{ photos: PreviewPhoto[]; hasMore: boolean }>(
    '/photos',
    { headers: contextHeaders(token), signal },
    { search, page },
  );

export const getPreviewThumbnail = async (token: string, id: string, signal: AbortSignal) => {
  const response = await request(`/photos/${id}/thumbnail`, { headers: contextHeaders(token), signal });
  return response.blob();
};

export const updatePreviewPhotoDate = (token: string, id: string, dateTimeOriginal: string) =>
  requestJson<{ sidecarQueued: boolean }>(`/photos/${id}/date`, {
    method: 'PUT',
    headers: { ...contextHeaders(token), 'Content-Type': 'application/json' },
    body: JSON.stringify({ dateTimeOriginal }),
  });

export type RoleHolder = {
  id: string;
  name: string;
  email: string;
  createdAt: string;
  grantedByName: string | null;
  active: boolean;
};

export type RoleCandidate = { id: string; name: string; email: string };

export const listRoles = (token: string, signal?: AbortSignal) =>
  requestJson<{ holders: RoleHolder[]; candidates: RoleCandidate[] }>('/roles', {
    headers: contextHeaders(token),
    signal,
  });

export const grantRole = (token: string, userId: string) =>
  requestJson<{ changed: boolean }>(`/roles/${userId}`, { method: 'PUT', headers: contextHeaders(token) });

export const revokeRole = (token: string, userId: string) =>
  requestJson<{ changed: boolean }>(`/roles/${userId}`, { method: 'DELETE', headers: contextHeaders(token) });
