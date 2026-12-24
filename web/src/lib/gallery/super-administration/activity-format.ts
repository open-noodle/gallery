import type { SuperAdministrationChange } from '#lib/gallery/super-administration/super-administration.query.ts';
import { DateTime } from 'luxon';
import type { Translations } from 'svelte-i18n';

type Translate = (key: Translations, options?: { values?: Record<string, string | number> }) => string;

/** One line of an entry's before-and-after list. */
export type ChangeLine = { label: string; from: string; to: string };

const fieldLabels: Record<string, Translations> = {
  dateTimeOriginal: 'date',
  timeZone: 'timezone',
  description: 'description',
  location: 'location',
  rating: 'rating',
  visibility: 'visibility',
  tags: 'tags',
  isFavorite: 'favorite',
  name: 'name',
  color: 'color',
  birthDate: 'date_of_birth',
  isHidden: 'hidden',
  petsEnabled: 'pets',
  thumbnailAssetId: 'super_administration.field_cover',
  faceRecognitionEnabled: 'super_administration.field_face_recognition',
  editorsCanAddMembers: 'super_administration.field_editors_add_members',
  editorsCanChangeRoles: 'super_administration.field_editors_change_roles',
  representativeFace: 'super_administration.field_representative_face',
};

/** The label of a changed field, or the field's own name for one this build does not know. */
export const fieldLabel = (t: Translate, field: string) => {
  const key = fieldLabels[field === 'latitude' || field === 'longitude' ? 'location' : field];
  return key ? t(key) : field;
};

/** The distinct labels of the fields an edit set. */
export const fieldLabelList = (t: Translate, fields: string[]) => [...new Set(fields.map((f) => fieldLabel(t, f)))];

const visibilityLabels = new Map<string, Translations>([
  ['timeline', 'timeline'],
  ['archive', 'archived'],
  ['hidden', 'hidden'],
  ['locked', 'locked_folder'],
]);

const roleLabels = new Map<string, Translations>([
  ['owner', 'owner'],
  ['editor', 'role_editor'],
  ['viewer', 'role_viewer'],
]);

export const roleLabel = (t: Translate, role: string) => {
  const label = roleLabels.get(role);
  return label ? t(label) : role;
};

const formatDate = (value: string, locale: string, dateOnly: boolean) => {
  // A date keeps the offset it was written with: the photo's own time zone, not the reader's.
  const date = DateTime.fromISO(value, { setZone: true }).setLocale(locale);
  if (!date.isValid) {
    return value;
  }
  return date.toLocaleString(dateOnly ? DateTime.DATE_MED : DateTime.DATETIME_MED);
};

const shorten = (text: string) => (text.length > 80 ? `${text.slice(0, 79)}…` : text);

export const formatValue = (t: Translate, locale: string, field: string, value: SuperAdministrationChange['from']) => {
  if (value === null || value === '') {
    return t('none');
  }
  if (typeof value === 'boolean') {
    return t(value ? 'super_administration.value_on' : 'super_administration.value_off');
  }
  switch (field) {
    case 'dateTimeOriginal': {
      return formatDate(String(value), locale, false);
    }
    case 'birthDate': {
      return formatDate(String(value), locale, true);
    }
    case 'visibility': {
      const label = visibilityLabels.get(String(value));
      return label ? t(label) : String(value);
    }
    case 'rating': {
      const stars = Number(value);
      if (stars === 0) {
        return t('none');
      }
      return stars < 0 ? t('super_administration.value_rejected') : '★'.repeat(stars);
    }
    case 'latitude':
    case 'longitude': {
      return Number(value).toFixed(5);
    }
    default: {
      return shorten(String(value));
    }
  }
};

/**
The before-and-after lines of an entry. Latitude and longitude read as one location; a cover change has no readable
value, so it shows only that it changed (through the field list) and gets no line.
*/
export const changeLines = (
  t: Translate,
  locale: string,
  changes: Record<string, SuperAdministrationChange> | undefined,
): ChangeLine[] => {
  if (!changes) {
    return [];
  }
  const lines: ChangeLine[] = [];
  const { latitude, longitude, ...rest } = changes;
  delete rest.thumbnailAssetId;
  if (latitude || longitude) {
    const point = (
      lat: SuperAdministrationChange['from'] | undefined,
      lon: SuperAdministrationChange['from'] | undefined,
    ) =>
      lat === null || lat === undefined || lon === null || lon === undefined
        ? t('none')
        : `${formatValue(t, locale, 'latitude', lat)}, ${formatValue(t, locale, 'longitude', lon)}`;
    lines.push({
      label: fieldLabel(t, 'location'),
      from: point(latitude?.from, longitude?.from),
      to: point(latitude?.to, longitude?.to),
    });
  }
  for (const [field, change] of Object.entries(rest)) {
    lines.push({
      label: fieldLabel(t, field),
      from: formatValue(t, locale, field, change.from),
      to: formatValue(t, locale, field, change.to),
    });
  }
  return lines;
};
