import {
  CompiledQuery,
  DummyDriver,
  Kysely,
  PostgresAdapter,
  PostgresIntrospector,
  PostgresQueryCompiler,
} from 'kysely';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import type { DB } from 'src/schema/index.js';

/*
Guards the path condition of the library scan's statements: a photo that a storage migration moved to S3 holds a key,
which never starts with `/`, and a scan must not trash it, also when it moved after the scan read its page. The
condition is all there is to check without a database, so it is read from the recorded SQL; the behaviour on a real
database is covered by `test/medium/specs/gallery/library-scan-s3-photos.medium.spec.ts`.
*/
const recordingRepository = () => {
  const queries: CompiledQuery[] = [];
  const db = new Kysely<DB>({
    dialect: {
      createAdapter: () => new PostgresAdapter(),
      createDriver: () => new DummyDriver(),
      createIntrospector: (db: Kysely<DB>) => new PostgresIntrospector(db),
      createQueryCompiler: () => new PostgresQueryCompiler(),
    },
    log: (event) => {
      if (event.level === 'query') {
        queries.push(event.query);
      }
    },
  });

  return { sut: new AssetRepository(db), last: () => queries.at(-1)! };
};

const id = '00000000-0000-0000-0000-000000000000';

describe(AssetRepository.name, () => {
  describe('setOffline', () => {
    it('only touches a row whose original is still a disk path', async () => {
      const { sut, last } = recordingRepository();

      await sut.setOffline([id], new Date());

      expect(last().sql).toContain('"createdAt" <');
      expect(last().sql).toContain('"originalPath" like');
      expect(last().parameters).toContain('/%');
    });
  });

  describe('setOnline', () => {
    it('has no path condition', async () => {
      const { sut, last } = recordingRepository();

      await sut.setOnline([id]);

      expect(last().sql).toContain('update "asset"');
      expect(last().sql).not.toContain('originalPath');
    });
  });

  describe('getLibraryScanPage', () => {
    it('reads only rows whose original is a disk path', async () => {
      const { sut, last } = recordingRepository();

      await sut.getLibraryScanPage(id, '');

      expect(last().sql).toContain('"originalPath" like');
      expect(last().parameters).toContain('/%');
    });
  });
});
