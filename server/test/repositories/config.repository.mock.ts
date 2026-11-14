import { Mocked, vitest } from 'vitest';
import { DatabaseExtension, ImmichEnvironment, ImmichWorker, LogFormat } from 'src/enum.js';
import { ConfigRepository, EnvData } from 'src/repositories/config.repository.js';
import type { RepositoryInterface } from 'src/types.js';

export const envData: EnvData = {
  port: 2283,
  environment: ImmichEnvironment.Production,
  logFormat: LogFormat.Console,
  configOverrides: {},
  deprecatedConfigVariables: [],

  buildMetadata: {},
  bull: {
    config: {
      connection: {},
      prefix: 'immich_bull',
    },
    queues: [{ name: 'queue-1' }],
  },

  cls: {
    config: {},
  },

  database: {
    config: {
      connectionType: 'parts',
      database: 'immich',
      host: 'database',
      port: 5432,
      username: 'postgres',
      password: 'postgres',
    },
    skipMigrations: false,
    vectorExtension: DatabaseExtension.VectorChord,
  },

  helmet: {
    config: {},
  },

  licensePublicKey: {
    client: 'client-public-key',
    server: 'server-public-key',
  },

  versionCheck: {
    url: 'https://version.immich.cloud/version',
  },

  network: {
    trustedProxies: [],
  },

  otel: {
    metrics: {
      hostMetrics: false,
    },
  },

  redis: {
    host: 'redis',
    port: 6379,
    db: 0,
  },

  resourcePaths: {
    lockFile: 'build-lock.json',
    geodata: {
      dateFile: '/build/geodata/geodata-date.txt',
      admin1: '/build/geodata/admin1CodesASCII.txt',
      admin2: '/build/geodata/admin2Codes.txt',
      cities500: '/build/geodata/cities500.txt',
      countryInfo: '/build/geodata/countryInfo.txt',
      naturalEarthCountriesPath: 'build/ne_10m_admin_0_countries.geojson',
    },
    web: {
      root: '/build/www',
      indexHtml: '/build/www/index.html',
    },
    corePlugin: '/build/plugins/immich-plugin-core',
    galleryPlugin: '/build/plugins/gallery-core',
  },

  setup: {
    allow: true,
  },

  storage: {
    backend: 'disk',
    ignoreMountCheckErrors: false,
    s3: {
      bucket: '',
      region: 'us-east-1',
      endpoint: undefined,
      accessKeyId: undefined,
      secretAccessKey: undefined,
      presignedUrlExpiry: 3600,
      serveMode: 'redirect',
    },
  },

  backupS3: {
    bucket: undefined,
    region: 'us-east-1',
    endpoint: undefined,
    accessKeyId: undefined,
    secretAccessKey: undefined,
    prefix: undefined,
  },

  telemetry: {
    apiPort: 8081,
    microservicesPort: 8082,
    metrics: new Set(),
  },

  workers: [ImmichWorker.Api, ImmichWorker.Microservices],

  plugins: {
    external: {
      allow: true,
      installFolder: '/app/data/plugins',
    },
  },

  noColor: false,

  peopleStatistics: false,
};

type MockEnvOverrides = Omit<Partial<EnvData>, 'storage'> & {
  storage?: Partial<EnvData['storage']>;
};

export const mockEnvData = (config: MockEnvOverrides): EnvData => ({
  ...envData,
  ...config,
  storage: { ...envData.storage, ...config.storage },
});
export const newConfigRepositoryMock = (): Mocked<RepositoryInterface<ConfigRepository>> => {
  return {
    getEnv: vitest.fn().mockReturnValue(mockEnvData({})),
    getWorker: vitest.fn().mockReturnValue(ImmichWorker.Api),
    isDev: vitest.fn().mockReturnValue(false),
    isProduction: vitest.fn().mockReturnValue(true),
  };
};
