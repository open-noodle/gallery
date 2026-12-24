import { changeLines, fieldLabelList, roleLabel } from '#lib/gallery/super-administration/activity-format.ts';
import { galleryNotificationLink } from '#lib/gallery/super-administration/changes-link.ts';
import type { NotificationDto } from '@immich/sdk';

// Returns the key, so the expectations name the translation each value uses.
const t = (key: string) => `[${key}]`;

describe('changeLines', () => {
  it('shows each changed value before and after', () => {
    expect(
      changeLines(t, 'en', {
        description: { from: null, to: 'Grandma at the beach' },
        rating: { from: 0, to: 4 },
        visibility: { from: 'timeline', to: 'archive' },
        isHidden: { from: false, to: true },
        tags: { from: null, to: 'beach, summer' },
      }),
    ).toEqual([
      { label: '[description]', from: '[none]', to: 'Grandma at the beach' },
      { label: '[rating]', from: '[none]', to: '★★★★' },
      { label: '[visibility]', from: '[timeline]', to: '[archived]' },
      { label: '[hidden]', from: '[super_administration.value_off]', to: '[super_administration.value_on]' },
      { label: '[tags]', from: '[none]', to: 'beach, summer' },
    ]);
  });

  it('keeps a date in the zone it was written in, not the reader’s', () => {
    const [line] = changeLines(t, 'en-US', {
      dateTimeOriginal: { from: '1970-01-01T00:00:00.000+00:00', to: '1998-06-14T09:30:00.000-05:00' },
    });
    expect(line.label).toBe('[date]');
    expect(line.from).toContain('1970');
    expect(line.to).toContain('Jun 14, 1998');
    expect(line.to).toContain('9:30');
  });

  it('reads latitude and longitude as one location and gives the cover no line', () => {
    expect(
      changeLines(t, 'en', {
        latitude: { from: null, to: 48.137154 },
        longitude: { from: null, to: 11.576124 },
        thumbnailAssetId: { from: 'a', to: 'b' },
      }),
    ).toEqual([{ label: '[location]', from: '[none]', to: '48.13715, 11.57612' }]);
  });

  it('shortens long text and names unknown fields by their own name', () => {
    const [line] = changeLines(t, 'en', { futureField: { from: 'x'.repeat(100), to: 'y' } });
    expect(line.label).toBe('futureField');
    expect(line.from).toHaveLength(80);
    expect(line.from.endsWith('…')).toBe(true);
  });

  it('is empty for an entry without changes, as an older server writes', () => {
    expect(changeLines(t, 'en', undefined)).toEqual([]);
  });
});

describe('labels', () => {
  it('names roles and folds latitude and longitude into one field', () => {
    expect(roleLabel(t, 'editor')).toBe('[role_editor]');
    expect(roleLabel(t, 'curator')).toBe('curator');
    expect(fieldLabelList(t, ['latitude', 'longitude', 'description'])).toEqual(['[location]', '[description]']);
  });
});

describe('galleryNotificationLink', () => {
  const notification = (data: unknown) => ({ data }) as unknown as NotificationDto;

  it('opens the owner’s changes from a super-administration notification only', () => {
    expect(galleryNotificationLink(notification(JSON.stringify({ superAdministration: 'changes' })))).toBe(
      '/user-settings?isOpen=super-administration-changes',
    );
    expect(galleryNotificationLink(notification(JSON.stringify({ other: true })))).toBeUndefined();
    expect(galleryNotificationLink(notification('not json'))).toBeUndefined();
    expect(galleryNotificationLink(notification(undefined))).toBeUndefined();
  });
});
