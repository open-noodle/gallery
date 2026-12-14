import {
  mdiAccount,
  mdiBank,
  mdiBriefcase,
  mdiCar,
  mdiFoodForkDrink,
  mdiHome,
  mdiMapMarkerRadius,
  mdiSchool,
  mdiStar,
  mdiUmbrellaBeach,
} from '@mdi/js';

export const SAVED_LOCATION_ICON_MAP: Record<string, string> = {
  star: mdiStar,
  home: mdiHome,
  work: mdiBriefcase,
  school: mdiSchool,
  food: mdiFoodForkDrink,
  car: mdiCar,
  beach: mdiUmbrellaBeach,
  culture: mdiBank,
  person: mdiAccount,
};

export function getSavedLocationIconSvg(key: string | null | undefined, fallback: string = mdiMapMarkerRadius): string {
  if (key && key in SAVED_LOCATION_ICON_MAP) {
    return SAVED_LOCATION_ICON_MAP[key];
  }
  return fallback;
}
