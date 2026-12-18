import { DummyDriver, Kysely, PostgresAdapter, PostgresIntrospector, PostgresQueryCompiler } from 'kysely';
import { FaceIdentityRepository, isNameFirstSearchTerm } from 'src/repositories/face-identity.repository.js';

type QueryRecord = {
  table: string;
  where: unknown[];
};

const makeDb = (rows: Record<string, Array<Record<string, unknown>>>) => {
  const queries: QueryRecord[] = [];
  const db = {
    selectFrom: vi.fn((table: string) => {
      const query: QueryRecord = { table, where: [] };
      queries.push(query);

      const builder = {
        leftJoin: vi.fn(() => builder),
        select: vi.fn((selection: unknown) => {
          if (typeof selection === 'function') {
            selection({
              selectFrom: () => ({
                select: () => ({
                  whereRef: () => ({
                    as: () => 0,
                  }),
                }),
              }),
            });
          }

          return builder;
        }),
        where: vi.fn((...args: unknown[]) => {
          query.where = args;
          return builder;
        }),
        execute: vi.fn(() => {
          const tableRows = rows[table] ?? [];
          const [column, operator, values] = query.where as [
            string | undefined,
            string | undefined,
            string[] | undefined,
          ];
          if (operator !== 'in' || !column || !values) {
            return tableRows;
          }

          const key = column.split('.').at(-1);
          return tableRows.filter((row) => key && values.includes(row[key] as string));
        }),
      };

      return builder;
    }),
  };

  return { db, queries };
};

describe(FaceIdentityRepository.name, () => {
  describe('getMergePropagationProfiles', () => {
    it('returns requested personal profiles in profile mode', async () => {
      const { db, queries } = makeDb({
        person: [
          {
            personGroupId: 'person-1',
            ownerId: 'owner-1',
            identityId: 'identity-1',
            type: 'person',
            name: 'Alice',
            faceCount: '4',
          },
          {
            personGroupId: 'person-2',
            ownerId: 'owner-2',
            identityId: 'identity-2',
            type: 'pet',
            name: 'Buddy',
            faceCount: 7,
          },
        ],
      });
      const sut = new FaceIdentityRepository(db as never);

      await expect(
        sut.getMergePropagationProfiles({ mode: 'profiles', personIds: ['person-1', 'person-1', ''] }),
      ).resolves.toEqual([
        {
          kind: 'person',
          id: 'person-1',
          ownerId: 'owner-1',
          identityId: 'identity-1',
          type: 'person',
          name: 'Alice',
          faceCount: 4,
        },
      ]);
      expect(queries).toMatchObject([{ table: 'person', where: ['person.personGroupId', 'in', ['person-1']] }]);
    });

    it('returns personal and shared-space profiles in identity mode', async () => {
      const { db, queries } = makeDb({
        person: [
          {
            personGroupId: 'person-1',
            ownerId: 'owner-1',
            identityId: 'identity-1',
            type: 'person',
            name: 'Alice',
            faceCount: 3,
          },
          {
            personGroupId: 'person-2',
            ownerId: 'owner-2',
            identityId: 'identity-2',
            type: 'person',
            name: 'Other',
            faceCount: 9,
          },
        ],
        shared_space_person: [
          {
            id: 'space-person-1',
            spaceId: 'space-1',
            identityId: 'identity-1',
            type: 'person',
            name: 'Alice Space',
            faceCount: '5',
          },
          {
            id: 'space-person-2',
            spaceId: 'space-2',
            identityId: 'identity-2',
            type: 'person',
            name: 'Other Space',
            faceCount: 8,
          },
        ],
      });
      const sut = new FaceIdentityRepository(db as never);

      await expect(
        sut.getMergePropagationProfiles({ mode: 'identities', identityIds: ['identity-1', 'identity-1', ''] }),
      ).resolves.toEqual([
        {
          kind: 'person',
          id: 'person-1',
          ownerId: 'owner-1',
          identityId: 'identity-1',
          type: 'person',
          name: 'Alice',
          faceCount: 3,
        },
        {
          kind: 'space-person',
          id: 'space-person-1',
          spaceId: 'space-1',
          identityId: 'identity-1',
          type: 'person',
          name: 'Alice Space',
          faceCount: 5,
        },
      ]);
      expect(queries).toMatchObject([
        { table: 'person', where: ['person_identity.identityId', 'in', ['identity-1']] },
        { table: 'shared_space_person', where: ['shared_space_person.identityId', 'in', ['identity-1']] },
      ]);
    });

    it('rejects mixed profile and identity lookup modes', async () => {
      const sut = new FaceIdentityRepository({} as never);

      await expect(
        sut.getMergePropagationProfiles({
          mode: 'profiles',
          personIds: ['person-1'],
          identityIds: ['identity-1'],
        } as never),
      ).rejects.toThrow('Cannot lookup merge propagation profiles by profile ids and identity ids in the same call');
    });
  });
});

// The identity backfill keeps its OWN copy of the space-person recount and orphan cleanup, and
// runs them while a library unmap is deleting assets. They touch the same shared_space_person
// rows as SharedSpaceRepository.recountPersons, so they need the same deadlock handling (#864).
const spaceMaintenanceDeadlock = () => Object.assign(new Error('deadlock detected'), { code: '40P01' });

const spaceMaintenanceDb = (execute: () => Promise<unknown>) => {
  const transaction = vi.fn(() => ({ execute }));
  return { db: { transaction } as any, transaction };
};

describe('FaceIdentityRepository space-person maintenance deadlock safety (#864)', () => {
  const ids = ['11111111-1111-4111-8111-111111111111'];

  const invoke = (db: any, method: string) => (new FaceIdentityRepository(db) as any)[method](ids) as Promise<void>;

  for (const method of ['recountSpacePersons', 'deleteOrphanedSpacePersons']) {
    it(`${method} re-drives in a fresh transaction when it is the deadlock victim`, async () => {
      let attempts = 0;
      const { db, transaction } = spaceMaintenanceDb(() => {
        attempts++;
        return attempts < 3 ? Promise.reject(spaceMaintenanceDeadlock()) : Promise.resolve(void 0);
      });

      await expect(invoke(db, method)).resolves.toBeUndefined();
      expect(transaction).toHaveBeenCalledTimes(3);
    });

    it(`${method} gives up once the attempt budget is spent`, async () => {
      const { db, transaction } = spaceMaintenanceDb(() => Promise.reject(spaceMaintenanceDeadlock()));

      await expect(invoke(db, method)).rejects.toMatchObject({ code: '40P01' });
      expect(transaction).toHaveBeenCalledTimes(5);
    });

    it(`${method} does not retry non-deadlock failures`, async () => {
      const { db, transaction } = spaceMaintenanceDb(() =>
        Promise.reject(Object.assign(new Error('nope'), { code: '23503' })),
      );

      await expect(invoke(db, method)).rejects.toMatchObject({ code: '23503' });
      expect(transaction).toHaveBeenCalledTimes(1);
    });

    it(`${method} opens no transaction for an empty id list`, async () => {
      const transaction = vi.fn();
      const sut = new FaceIdentityRepository({ transaction } as any) as any;

      await expect(sut[method]([])).resolves.toBeUndefined();
      expect(transaction).not.toHaveBeenCalled();
    });
  }
});

const captureQueries = () => {
  const statements: string[] = [];
  const db = new Kysely<any>({
    dialect: {
      createAdapter: () => new PostgresAdapter(),
      createDriver: () => new DummyDriver(),
      createIntrospector: (kysely) => new PostgresIntrospector(kysely),
      createQueryCompiler: () => new PostgresQueryCompiler(),
    },
    log: (event) => {
      if (event.level === 'query') {
        statements.push(event.query.sql);
      }
    },
  });
  return { sut: new FaceIdentityRepository(db as any), statements };
};

const identityPage = (searchName?: string) => ({
  userId: 'user-id',
  withHidden: false,
  limit: 50,
  offset: 0,
  minimumFaceCount: 3,
  searchName,
  hasTimelineSpaces: true,
});

const blank = (length: number) => ' '.repeat(length);

describe('isNameFirstSearchTerm', () => {
  it.each([
    'a',
    'an',
    ' a',
    'a ',
    'Ann Lee',
    '%a',
    'a_',
    String.raw`\a`,
    'é',
    '0',
    '\t',
    '％a',
    'e\u{301}',
    '\u{301}a',
  ])('accepts %j', (term) => {
    expect(isNameFirstSearchTerm(term)).toBe(true);
  });

  // The names are compared through f_unaccent, which turns `∖ ﹨ ＼` into `\`, `﹪ ％` into `%` and `＿` into `_`,
  // and deletes combining marks.
  it.each([
    undefined,
    '',
    blank(1),
    blank(3),
    '%',
    '_',
    '%_',
    '\\',
    String.raw` % _ \ `,
    '\u{2216}',
    '\u{FE68}',
    '\u{FE6A}',
    '\u{FF05}',
    '\u{FF3C}',
    '\u{FF3F}',
    ' ％＿＼ ',
    '\u{301}',
    ' \u{301}\u{308} ',
    '%\u{20DD}',
  ])('keeps %j on the general path', (term) => {
    expect(isNameFirstSearchTerm(term)).toBe(false);
  });
});

describe('FaceIdentityRepository.getAccessiblePeopleIdentityPage routing (#1234)', () => {
  it('runs the name-first query for a term with a literal character', async () => {
    const { sut, statements } = captureQueries();
    await sut.getAccessiblePeopleIdentityPage(identityPage('an'));

    expect(statements).toHaveLength(1);
    expect(statements[0]).toContain('candidate_profiles');
    expect(statements[0]).not.toContain('accessible_faces AS');
  });

  it.each([undefined, '', blank(3), '%', '_'])('keeps the general query for %j', async (searchName) => {
    const { sut, statements } = captureQueries();
    await sut.getAccessiblePeopleIdentityPage(identityPage(searchName));

    expect(statements).toHaveLength(1);
    expect(statements[0]).toContain('accessible_faces AS');
    expect(statements[0]).not.toContain('candidate_profiles');
  });

  it('keeps the general query for the filter suggestions, which search with an empty name', async () => {
    const { sut, statements } = captureQueries();
    vi.spyOn(sut as any, 'hasTimelineSpaces').mockResolvedValue(true);
    await sut.getAccessiblePersonFilterSuggestions('user-id', { limit: 100 });

    expect(statements[0]).toContain('accessible_faces AS');
    expect(statements.join('\n')).not.toContain('candidate_profiles');
  });
});
