import type { FamilyMemberResponseDto, FamilyTreeResponseDto } from '@immich/sdk';
import { toFamilyGraph } from './graph.ts';

export const member = (id: string, rest: Partial<FamilyMemberResponseDto> = {}): FamilyMemberResponseDto => ({
  id,
  name: id[0].toUpperCase() + id.slice(1),
  isPlaceholder: false,
  born: null,
  died: null,
  bornApprox: false,
  diedApprox: false,
  isDeceased: false,
  notes: '',
  version: 1,
  syncs: [],
  ...rest,
});

type Build = {
  people: (string | [string, Partial<FamilyMemberResponseDto>])[];
  couples?: [string, string, Partial<FamilyTreeResponseDto['partnerships'][number]>?][];
  /** child -> parents; a `+` in front marks an extra parent */
  parents?: Record<string, string[]>;
  opening?: string;
  role?: FamilyTreeResponseDto['role'];
};

export const familyTree = ({ people, couples = [], parents = {}, opening, role }: Build): FamilyTreeResponseDto => ({
  id: 'tree',
  name: 'Tree',
  role: role ?? ('editor' as FamilyTreeResponseDto['role']),
  spaces: [],
  sharedWithYou: false,
  revision: 1,
  openingMemberId: opening ?? null,
  members: people.map((person) => (typeof person === 'string' ? member(person) : member(person[0], person[1]))),
  partnerships: couples.map(([memberAId, memberBId, rest]) => ({
    id: `${memberAId}-${memberBId}`,
    memberAId,
    memberBId,
    status: 'partnered' as never,
    startDate: null,
    endDate: null,
    version: 1,
    ...rest,
  })),
  parents: Object.entries(parents).flatMap(([childId, ids]) =>
    ids.map((raw) => ({
      childId,
      parentId: raw.replace('+', ''),
      kind: null,
      isMain: !raw.startsWith('+'),
      version: 1,
    })),
  ),
});

export const familyGraph = (build: Build) => toFamilyGraph(familyTree(build));

/** theo + vera (ended) -> alex, juno; theo + lena -> nico; johan + ruth -> theo; ruth's own parents abe + hester */
export const marais = (): Build => ({
  people: [
    ['johan', { born: '1921' }],
    ['ruth', { born: '1926' }],
    ['abe', { born: '1894' }],
    ['hester', { born: '1899' }],
    ['theo', { born: '1952' }],
    ['vera', { born: '1954' }],
    ['lena', { born: '1960' }],
    ['alex', { born: '1980' }],
    ['juno', { born: '1983' }],
    ['nico', { born: '1990' }],
  ],
  couples: [
    ['johan', 'ruth', { startDate: '1949' }],
    ['abe', 'hester', { startDate: '1922' }],
    ['theo', 'vera', { startDate: '1977', endDate: '1985', status: 'divorced' as never }],
    ['theo', 'lena', { startDate: '1988-06' }],
  ],
  parents: {
    theo: ['johan', 'ruth'],
    ruth: ['abe', 'hester'],
    alex: ['theo', 'vera'],
    juno: ['theo', 'vera'],
    nico: ['theo', 'lena'],
  },
});
