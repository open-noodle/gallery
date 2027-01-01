import { omit } from 'lodash-es';
import z from 'zod';
import { ScopedPersonTokenSchema } from 'src/gallery/dtos/scoped-person-token.js';
import type { UserPreferences } from 'src/types.js';

const profileKeys = (ids: string[]): string[] => ids.map((id) => id.toLowerCase().replace(/^person:/, ''));

const PeopleCollectionSchema = z
  .object({
    name: z.string().trim().min(1).max(100).describe('Collection name'),
    personIds: z
      .array(ScopedPersonTokenSchema)
      .min(2)
      .max(20)
      .refine((ids) => new Set(profileKeys(ids)).size === ids.length, 'Choose distinct people')
      .describe('People who must all appear in each result'),
  })
  .meta({ id: 'PeopleCollection' });

export const PeopleCollectionPreferences = {
  collections: z
    .array(PeopleCollectionSchema)
    .max(100)
    .refine((items) => {
      const groups = items.map(({ personIds }) => profileKeys(personIds).sort().join(','));
      return new Set(groups).size === items.length;
    }, 'Each group of people can be saved only once')
    .optional()
    .describe(
      'Personal collections on the People page. Send the full list to replace it or an empty list to clear it.',
    ),
};

export type PeopleCollectionPreferences = z.infer<z.ZodObject<typeof PeopleCollectionPreferences>>;

export const withPeopleCollections = (preferences: UserPreferences): UserPreferences => ({
  ...preferences,
  people: { collections: [], ...preferences.people },
});

export const withoutPeopleCollections = <T extends { people?: PeopleCollectionPreferences }>(preferences: T) =>
  preferences.people ? { ...preferences, people: omit(preferences.people, 'collections') } : preferences;
