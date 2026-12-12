import { galleryAppHeader } from '#lib/gallery/client-header.ts';
import { createUrl } from '#lib/utils.ts';
import { queryOptions } from '@tanstack/svelte-query';

const basePath = '/gallery/super-administration';

export class SuperAdministrationError extends Error {
  constructor(public status: number) {
    super(`Super-administration request failed (${status})`);
  }
}

const requestJson = async <T>(path: string, options: RequestInit = {}): Promise<T> => {
  const response = await fetch(createUrl(basePath + path), {
    ...options,
    headers: galleryAppHeader,
    cache: 'no-store',
    redirect: 'error',
  });
  if (!response.ok) {
    throw new SuperAdministrationError(response.status);
  }
  return response.json();
};

// An older server has no such route: the 404 reads as "not a super-administrator", so every control stays hidden.
export const getSuperAdministrationStatusQuery = (userId: string) =>
  queryOptions({
    queryKey: ['gallery-super-administration-status', userId],
    retry: false,
    staleTime: 30_000,
    async queryFn({ signal }): Promise<boolean> {
      const status = await requestJson<{ available?: boolean }>('/status', { signal });
      return status.available === true;
    },
  });

export type RoleHolder = {
  id: string;
  name: string;
  email: string;
  createdAt: string;
  grantedByName: string | null;
  grantedByOperator: boolean;
  canRevoke: boolean;
  active: boolean;
};

export type RoleCandidate = { id: string; name: string; email: string };

export const listRoles = (signal?: AbortSignal) =>
  requestJson<{ holders: RoleHolder[]; candidates: RoleCandidate[] }>('/roles', { signal });

export const grantRole = (userId: string) => requestJson<{ changed: boolean }>(`/roles/${userId}`, { method: 'PUT' });

export const revokeRole = (userId: string) =>
  requestJson<{ changed: boolean }>(`/roles/${userId}`, { method: 'DELETE' });
