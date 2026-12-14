export interface SavedLocationDto {
  id: string;
  userId: string;
  name: string;
  label: string;
  description: string | null;
  latitude: number;
  longitude: number;
  radius: number;
  isFavorite: boolean;
  icon: string | null;
  createdAt: string;
  updatedAt: string;
}

export interface CreateSavedLocationPayload {
  name: string;
  label: string;
  description?: string | null;
  latitude: number;
  longitude: number;
  radius?: number;
  icon?: string | null;
}

export interface UpdateSavedLocationPayload {
  name?: string;
  label?: string;
  description?: string | null;
  latitude?: number;
  longitude?: number;
  isFavorite?: boolean;
  radius?: number;
  icon?: string | null;
}

async function requestJson<T>(url: string, init?: RequestInit): Promise<T> {
  const res = await fetch(url, {
    credentials: 'include',
    ...init,
    headers: {
      'Content-Type': 'application/json',
      ...init?.headers,
    },
  });

  if (!res.ok) {
    let message = `Request failed (${res.status})`;
    try {
      const data = await res.json();
      if (data?.message) {
        message = Array.isArray(data.message) ? data.message.join(', ') : String(data.message);
      }
    } catch {
      // ignore non-json error body
    }
    throw new Error(message);
  }

  if (res.status === 204) {
    return undefined as T;
  }

  return (await res.json()) as T;
}

export function getSavedLocations(): Promise<SavedLocationDto[]> {
  return requestJson<SavedLocationDto[]>('/api/saved-locations');
}

export function findSavedLocationsByProximity(latitude: number, longitude: number): Promise<SavedLocationDto[]> {
  const params = new URLSearchParams({
    latitude: String(latitude),
    longitude: String(longitude),
  });
  return requestJson<SavedLocationDto[]>(`/api/saved-locations/proximity?${params.toString()}`);
}

export function createSavedLocation(payload: CreateSavedLocationPayload): Promise<SavedLocationDto> {
  return requestJson<SavedLocationDto>('/api/saved-locations', {
    method: 'POST',
    body: JSON.stringify(payload),
  });
}

export function updateSavedLocation(id: string, payload: UpdateSavedLocationPayload): Promise<SavedLocationDto> {
  return requestJson<SavedLocationDto>(`/api/saved-locations/${encodeURIComponent(id)}`, {
    method: 'PUT',
    body: JSON.stringify(payload),
  });
}

export function deleteSavedLocation(id: string): Promise<void> {
  return requestJson<void>(`/api/saved-locations/${encodeURIComponent(id)}`, {
    method: 'DELETE',
  });
}
