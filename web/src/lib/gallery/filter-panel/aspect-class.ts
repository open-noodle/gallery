import { AssetAspectClass } from '@immich/sdk';
import {
  mdiCropLandscape,
  mdiCropPortrait,
  mdiCropSquare,
  mdiPanoramaHorizontalOutline,
  mdiPanoramaVerticalOutline,
} from '@mdi/js';
import type { Translations } from 'svelte-i18n';

/**
The five aspect classes in the order the filter section, the URL and the chips use
(specs/2026-11-06-aspect-ratio-filter-design.md, "Classes"). The server computes the class from the
stored width and height; the web app only selects and forwards it.
*/
export const ASPECT_CLASSES: readonly AssetAspectClass[] = [
  AssetAspectClass.Landscape,
  AssetAspectClass.Square,
  AssetAspectClass.Portrait,
  AssetAspectClass.PanoramaWide,
  AssetAspectClass.PanoramaTall,
] as const;

export const ASPECT_CLASS_LABEL_KEYS: Record<AssetAspectClass, Translations> = {
  [AssetAspectClass.Landscape]: 'filter_aspect_landscape',
  [AssetAspectClass.Square]: 'filter_aspect_square',
  [AssetAspectClass.Portrait]: 'filter_aspect_portrait',
  [AssetAspectClass.PanoramaWide]: 'filter_aspect_panorama_wide',
  [AssetAspectClass.PanoramaTall]: 'filter_aspect_panorama_tall',
};

export const ASPECT_CLASS_ICONS: Record<AssetAspectClass, string> = {
  [AssetAspectClass.Landscape]: mdiCropLandscape,
  [AssetAspectClass.Square]: mdiCropSquare,
  [AssetAspectClass.Portrait]: mdiCropPortrait,
  [AssetAspectClass.PanoramaWide]: mdiPanoramaHorizontalOutline,
  [AssetAspectClass.PanoramaTall]: mdiPanoramaVerticalOutline,
};

export function isAspectClass(value: unknown): value is AssetAspectClass {
  return typeof value === 'string' && (ASPECT_CLASSES as readonly string[]).includes(value);
}

/** Keep only known classes, drop duplicates, and return them in table order. */
export function normalizeAspectClasses(values: readonly unknown[] | undefined): AssetAspectClass[] {
  if (!values) {
    return [];
  }
  return ASPECT_CLASSES.filter((value) => values.includes(value));
}

/** The request value: the selected classes in table order, or `undefined` when none is selected. */
export function aspectClassesParam(selected: readonly AssetAspectClass[] | undefined): AssetAspectClass[] | undefined {
  const classes = normalizeAspectClasses(selected);
  return classes.length > 0 ? classes : undefined;
}

/** Set `aspectClasses` on a request payload when at least one class is selected. */
export function applyAspectClasses<T extends Record<string, unknown>>(
  base: T,
  selected: readonly AssetAspectClass[] | undefined,
): T {
  const classes = aspectClassesParam(selected);
  if (classes) {
    (base as Record<string, unknown>).aspectClasses = classes;
  }
  return base;
}

/** The section offers a choice only when the set holds at least two classes. A missing field counts as none. */
export function hasAspectChoice(present: readonly AssetAspectClass[] | undefined): boolean {
  return (present?.length ?? 0) >= 2;
}

export const ASPECT_URL_PARAM = 'aspect';

export function encodeAspectParam(params: URLSearchParams, selected: readonly AssetAspectClass[] | undefined): void {
  const classes = aspectClassesParam(selected);
  if (classes) {
    params.set(ASPECT_URL_PARAM, classes.join(','));
  }
}

export function decodeAspectParam(value: string | null): AssetAspectClass[] | undefined {
  const classes = normalizeAspectClasses(value?.split(',').map((item) => item.trim()));
  return classes.length > 0 ? classes : undefined;
}
