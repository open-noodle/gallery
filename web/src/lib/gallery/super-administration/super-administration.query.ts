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

export type SuperAdministrationStatus = {
  /** The caller holds the role and may use it. */
  available: boolean;
  /** The server says nobody holds the role yet. False when someone does, and when the server is too old to say. */
  unclaimed: boolean;
};

const readStatus = (status: { available?: boolean; configured?: boolean }): SuperAdministrationStatus => ({
  available: status.available === true,
  unclaimed: status.configured === false,
});

// An older server has no such route: the 404 reads as "not a super-administrator", so every control stays hidden.
export const getSuperAdministrationStatusQuery = (userId: string) =>
  queryOptions({
    // Starts with its API path, so upstream's resource events reach it (query-keys.gallery.spec.ts).
    queryKey: ['gallery', 'super-administration', 'status', userId],
    retry: false,
    staleTime: 30_000,
    async queryFn({ signal }): Promise<SuperAdministrationStatus> {
      return readStatus(await requestJson('/status', { signal }));
    },
  });

/** Status for a page loader. Only administrators may ask; anyone else, and an older server, reads as no role. */
export const loadSuperAdministrationStatus = async (isAdmin: boolean): Promise<SuperAdministrationStatus> => {
  if (!isAdmin) {
    return { available: false, unclaimed: false };
  }
  try {
    return readStatus(await requestJson('/status'));
  } catch {
    return { available: false, unclaimed: false };
  }
};

export type SuperAdministrationSpace = {
  id: string;
  name: string;
  createdAt: string;
  ownerName: string | null;
  memberCount: number;
  isMember: boolean;
};

export const listSpaces = (signal?: AbortSignal) => requestJson<SuperAdministrationSpace[]>('/spaces', { signal });

/** A value before and after a change. Older servers record only which fields changed. */
export type SuperAdministrationChange = {
  from: string | number | boolean | null;
  to: string | number | boolean | null;
};

export type SuperAdministrationActivityDetails = {
  fields?: string[];
  changes?: Record<string, SuperAdministrationChange>;
  userId?: string;
  role?: string;
  previousRole?: string;
  count?: number;
  albumId?: string;
  personId?: string;
  libraryId?: string;
  name?: string;
};

export type SuperAdministrationActivity = {
  id: string;
  operation: string;
  details: SuperAdministrationActivityDetails | null;
  createdAt: string;
  actorId: string;
  actorName: string | null;
  ownerId: string | null;
  ownerName: string | null;
  memberName: string | null;
  albumName: string | null;
  // Added with person and library tools; absent from older servers.
  personName?: string | null;
  libraryName?: string | null;
  targetId: string | null;
  targetType: 'asset' | 'album' | 'space' | 'stack' | null;
  targetName: string | null;
};

const page = (path: string, { before, signal }: { before?: string; signal?: AbortSignal }) =>
  requestJson<SuperAdministrationActivity[]>(
    `${path}?limit=50${before ? `&before=${encodeURIComponent(before)}` : ''}`,
    { signal },
  );

/** The whole log, for super-administrators. */
export const listActivity = (options: { before?: string; signal?: AbortSignal } = {}) => page('/activity', options);

/**
What super-administrators changed on the signed-in account's own items. An older server has no such endpoint: the
caller treats the failure as nothing to show.
*/
export const listChanges = (options: { before?: string; signal?: AbortSignal } = {}) => page('/changes', options);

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
