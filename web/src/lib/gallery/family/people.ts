import { ScopedPersonProfileType, Type, type FamilyTreePersonResponseDto, type FamilyTreeProfile } from '@immich/sdk';
import type { NewPerson } from './plan.ts';

export const profileRef = (profile: FamilyTreeProfile) =>
  profile.type === Type.SpacePerson
    ? { type: ScopedPersonProfileType.SpacePerson, id: profile.id, spaceId: profile.spaceId }
    : { type: ScopedPersonProfileType.Person, id: profile.id };

export const newPersonOf = (person: FamilyTreePersonResponseDto): NewPerson => ({
  type: 'profile',
  name: person.name,
  profile: profileRef(person.profile),
  birthDate: person.birthDate,
});
