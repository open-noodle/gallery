import { BadRequestException } from '@nestjs/common';
import { get, snakeCase } from 'lodash-es';
import { AdminConfigDto, SystemConfig, configFields, defaults } from 'src/dtos/config.dto.js';
import {
  AudioCodec,
  CQMode,
  Colorspace,
  ConfigSource,
  HlsVideoResolution,
  ImageEffort,
  ImageFormat,
  LogLevel,
  OAuthTokenEndpointAuthMethod,
  QueueName,
  ReleaseChannel,
  SystemMetadataKey,
  ToneMapping,
  TranscodeHardwareAcceleration,
  TranscodePolicy,
  VideoCodec,
  VideoContainer,
} from 'src/enum.js';
import { MEMORY_TYPE_KEYS } from 'src/gallery/services/memory-rules/memory-type.metadata.js';
import { Resource } from 'src/resource-paths.js';
import { SystemConfigService } from 'src/services/system-config.service.js';
import type { DeepPartial } from 'src/types.js';
import { mockEnvData } from 'test/repositories/config.repository.mock.js';
import { mockAdmins } from 'test/repositories/user.repository.mock.js';
import { ServiceMocks, expectResourceEvents, newTestService } from 'test/utils.js';

const partialConfig = {
  ffmpeg: { crf: 30 },
  oauth: { autoLaunch: true },
  memories: { retentionDays: 0 },
  trash: { days: 10 },
  user: { deleteDelay: 15 },
} satisfies DeepPartial<SystemConfig>;

/**
Every registry memory type, with alternating values. `memories.types` is a `z.record` whose keys
are data rather than schema, so an override map that gets truncated, key-filtered, or collapsed to
a single boolean must not be able to satisfy a deep-equality assertion against this.
*/
const buildAlternatingMemoryTypes = (): Record<string, boolean> =>
  Object.fromEntries(MEMORY_TYPE_KEYS.map((key, index) => [key, index % 2 === 0]));

/**
Wires the system-metadata mock as a real read/write store, so a round-trip assertion reads back
whatever `updateConfig` actually persisted instead of a value the mock was primed to return.
*/
const useMetadataStore = (mocks: ServiceMocks) => {
  const store: { partial: DeepPartial<SystemConfig> } = { partial: {} };

  mocks.systemMetadata.get.mockImplementation((key) =>
    Promise.resolve(key === SystemMetadataKey.SystemConfig ? store.partial : null),
  );
  mocks.systemMetadata.set.mockImplementation((key, value) => {
    if (key === SystemMetadataKey.SystemConfig) {
      store.partial = value as DeepPartial<SystemConfig>;
    }
    return Promise.resolve();
  });

  return store;
};

const updatedConfig = Object.freeze<SystemConfig>({
  job: {
    [QueueName.BackgroundTask]: { concurrency: 5 },
    [QueueName.PeopleBackfill]: { concurrency: 1 },
    [QueueName.SmartSearch]: { concurrency: 2 },
    [QueueName.MetadataExtraction]: { concurrency: 5 },
    [QueueName.FaceDetection]: { concurrency: 2 },
    [QueueName.Search]: { concurrency: 5 },
    [QueueName.Sidecar]: { concurrency: 5 },
    [QueueName.Library]: { concurrency: 5 },
    [QueueName.Migration]: { concurrency: 5 },
    [QueueName.ThumbnailGeneration]: { concurrency: 3 },
    [QueueName.VideoConversion]: { concurrency: 1 },
    [QueueName.Notification]: { concurrency: 5 },
    [QueueName.Ocr]: { concurrency: 1 },
    [QueueName.PetDetection]: { concurrency: 1 },
    [QueueName.Workflow]: { concurrency: 5 },
    [QueueName.IntegrityCheck]: { concurrency: 1 },
    [QueueName.Editor]: { concurrency: 2 },
    [QueueName.Classification]: { concurrency: 1 },
    [QueueName.QualityAnalysis]: { concurrency: 2 },
    [QueueName.SpatialScene]: { concurrency: 1 },
    [QueueName.PersonCover]: { concurrency: 1 },
    [QueueName.AssetVersions]: { concurrency: 1 },
  },
  backup: {
    database: {
      enabled: true,
      cronExpression: '0 02 * * *',
      keepLastAmount: 14,
      s3: { enabled: false },
    },
  },
  upload: {
    maxSize: null,
    minSize: 1,
    maxAppendSize: null,
    minAppendSize: null,
    maxAge: 259_200,
  },
  ffmpeg: {
    crf: 30,
    threads: 0,
    preset: 'ultrafast',
    targetAudioCodec: AudioCodec.Aac,
    acceptedAudioCodecs: [AudioCodec.Aac, AudioCodec.Mp3, AudioCodec.Opus],
    targetResolution: '720',
    targetVideoCodec: VideoCodec.H264,
    acceptedVideoCodecs: [VideoCodec.H264],
    acceptedContainers: [VideoContainer.Mov, VideoContainer.Ogg, VideoContainer.Webm],
    maxBitrate: '0',
    bframes: -1,
    refs: 0,
    gopSize: 0,
    temporalAQ: false,
    cqMode: CQMode.Auto,
    twoPass: false,
    preferredHwDevice: 'auto',
    transcode: TranscodePolicy.Required,
    accel: TranscodeHardwareAcceleration.Disabled,
    accelDecode: true,
    tonemap: ToneMapping.Hable,
    realtime: {
      enabled: false,
      videoCodecs: [VideoCodec.H264, VideoCodec.Hevc],
      resolutions: [HlsVideoResolution.p480, HlsVideoResolution.p720, HlsVideoResolution.p1080],
    },
    dataSaver: { enabled: false, targetVideoCodec: VideoCodec.Hevc, targetResolution: '720', maxBitrate: '1500k' },
  },
  integrityChecks: {
    untrackedFiles: {
      enabled: true,
      cronExpression: '0 03 * * *',
    },
    missingFiles: {
      enabled: true,
      cronExpression: '0 03 * * *',
    },
    checksumFiles: {
      enabled: true,
      cronExpression: '0 03 * * *',
      timeLimit: 60 * 60 * 1000,
      percentageLimit: 1,
    },
  },
  logging: {
    enabled: true,
    level: LogLevel.Log,
  },
  metadata: {
    faces: {
      import: false,
    },
  },
  machineLearning: {
    enabled: true,
    urls: ['http://immich-machine-learning:3003'],
    availabilityChecks: {
      enabled: true,
      interval: 30_000,
      timeout: 2000,
    },
    clip: {
      enabled: true,
      modelName: 'ViT-B-16-SigLIP2__webli',
      maxDistance: 0,
    },
    duplicateDetection: {
      enabled: true,
      maxDistance: 0.01,
    },
    facialRecognition: {
      enabled: true,
      modelName: 'buffalo_l',
      minScore: 0.7,
      maxDistance: 0.5,
      minFaces: 3,
      suggestions: { enabled: true, maxDistance: 0.7 },
      video: {
        enabled: false,
        sampleInterval: 2,
        sceneDetection: true,
        maxFrames: 1800,
        tiledDetection: false,
        maxDistance: 0.5,
        minFaceSize: 20,
        minSightings: 1,
        createPeople: true,
        minRecognitionScore: 0.75,
      },
      covers: { enabled: true },
    },
    ocr: {
      enabled: true,
      modelName: 'PP-OCRv5_mobile',
      minDetectionScore: 0.5,
      minRecognitionScore: 0.8,
      maxResolution: 736,
    },
    petDetection: {
      enabled: false,
      modelName: 'rfdetr-nano',
      minScore: 0.3,
      video: {
        enabled: false,
        sampleInterval: 2,
        sceneDetection: true,
        maxFrames: 900,
        maxDistance: 0.55,
        minSightings: 2,
      },
    },
    petRecognition: {
      enabled: false,
      modelName: 'pet-recognition-base',
      maxDistance: 0.55,
      minFaces: 1,
    },
    spatialScene: {
      enabled: false,
      modelName: 'depth-anything-v2-small',
      offer: 'suitable',
      minBoundarySharpness: 0.03,
      minEdgeDensity: 0.02,
      minForegroundRatio: 0.01,
      maxForegroundRatio: 0.75,
      minFaceHeight: 0.03,
    },
  },
  map: {
    enabled: true,
    lightStyle: 'https://tiles.openfreemap.org/styles/positron',
    darkStyle: 'https://tiles.openfreemap.org/styles/dark',
  },
  nightlyTasks: {
    startTime: '00:00',
    databaseCleanup: true,
    clusterNewFaces: true,
    clusterNewPets: true,
    missingThumbnails: true,
    generateMemories: true,
    syncQuotaUsage: true,
    removeStaleUploads: true,
  },
  memories: {
    retentionDays: 0,
    birthday: true,
    recentTrips: true,
    types: {},
    themeMaxDistance: 0.75,
    personThrowbackDormancyMonths: 6,
  },
  reverseGeocoding: {
    enabled: true,
  },
  oauth: {
    accountManagementUrl: '',
    autoLaunch: true,
    autoRegister: true,
    buttonText: 'Login with OAuth',
    clientId: '',
    clientSecret: '',
    defaultStorageQuota: null,
    enabled: false,
    issuerUrl: '',
    endSessionEndpoint: '',
    mobileOverrideEnabled: false,
    mobileRedirectUri: '',
    prompt: '',
    scope: 'openid email profile',
    signingAlgorithm: 'RS256',
    profileSigningAlgorithm: 'none',
    tokenEndpointAuthMethod: OAuthTokenEndpointAuthMethod.ClientSecretPost,
    timeout: 30_000,
    allowInsecureRequests: false,
    storageLabelClaim: 'preferred_username',
    storageQuotaClaim: 'immich_quota',
    roleClaim: 'immich_role',
  },
  passkey: {
    enabled: true,
    domain: null,
    additionalDomains: [],
  },
  passwordLogin: {
    enabled: true,
  },
  server: {
    externalDomain: '',
    loginPageMessage: '',
    publicUsers: true,
    mergePeopleAcrossOwners: false,
    spaceEditorsCanAddMembers: false,
    spaceEditorsCanChangeRoles: false,
    assetVersions: { enabled: false, detectEdits: false },
  },
  storageTemplate: {
    enabled: false,
    hashVerificationEnabled: true,
    template: '{{y}}/{{y}}-{{MM}}-{{dd}}/{{filename}}',
  },
  storageUsage: {
    includeDerivatives: false,
  },
  image: {
    thumbnail: {
      size: 360,
      format: ImageFormat.Webp,
      quality: 80,
      progressive: false,
      effort: ImageEffort.Medium,
    },
    preview: {
      size: 1440,
      format: ImageFormat.Jpeg,
      quality: 80,
      progressive: false,
      effort: ImageEffort.Medium,
    },
    fullsize: { enabled: false, format: ImageFormat.Jpeg, quality: 80, progressive: false, effort: ImageEffort.Medium },
    colorspace: Colorspace.P3,
    extractEmbedded: false,
  },
  newVersionCheck: {
    enabled: true,
    channel: ReleaseChannel.Stable,
  },
  trash: {
    enabled: true,
    days: 10,
  },
  theme: {
    customCss: '',
  },
  library: {
    scan: {
      enabled: true,
      cronExpression: '0 0 * * *',
    },
    watch: {
      enabled: false,
    },
  },
  user: {
    deleteDelay: 15,
  },
  notifications: {
    smtp: {
      enabled: false,
      from: '',
      replyTo: '',
      transport: {
        host: '',
        port: 587,
        secure: false,
        username: '',
        password: '',
        ignoreCert: false,
      },
    },
    apprise: {
      enabled: false,
      url: '',
      configId: '',
      username: '',
      password: '',
      timeout: 20,
    },
  },
  templates: {
    email: {
      albumInviteTemplate: '',
      welcomeTemplate: '',
      albumUpdateTemplate: '',
    },
  },
  classification: {
    enabled: true,
    categories: [],
  },
});

describe(SystemConfigService.name, () => {
  let sut: SystemConfigService;
  let mocks: ServiceMocks;

  beforeEach(() => {
    ({ sut, mocks } = newTestService(SystemConfigService));
    mocks.user.getAdminIds.mockResolvedValue([]);
  });

  it('should work', () => {
    expect(sut).toBeDefined();
  });

  describe('getDefaults', () => {
    it('should return the default config', () => {
      mocks.systemMetadata.get.mockResolvedValue(partialConfig);

      expect(sut.getAdminConfigDefaults()).toEqual(defaults);
      expect(mocks.systemMetadata.get).not.toHaveBeenCalled();
    });
  });

  describe('getConfig', () => {
    it('should return the default config', async () => {
      mocks.systemMetadata.get.mockResolvedValue({});

      await expect(sut.getAdminConfig()).resolves.toEqual(defaults);
    });

    it('should merge the overrides', async () => {
      mocks.systemMetadata.get.mockResolvedValue({
        ffmpeg: { crf: 30 },
        oauth: { autoLaunch: true },
        memories: { retentionDays: 0 },
        trash: { days: 10 },
        user: { deleteDelay: 15 },
      });

      await expect(sut.getAdminConfig()).resolves.toEqual(updatedConfig);
    });

    it('should layer the config file over the database', async () => {
      mocks.config.getEnv.mockReturnValue(mockEnvData({ configFile: 'immich-config.json' }));
      mocks.systemMetadata.get.mockResolvedValue({ ffmpeg: { crf: 25 }, trash: { days: 10 } });
      mocks.systemMetadata.readFile.mockResolvedValue(JSON.stringify({ ffmpeg: { crf: 30 } }));

      const config = await sut.getAdminConfig();

      expect(config.ffmpeg.crf).toBe(30);
      expect(config.trash.days).toBe(10);
    });

    it('applies an environment variable override', async () => {
      mocks.config.getEnv.mockReturnValue(
        mockEnvData({ configOverrides: { IMMICH_CONFIG_FFMPEG_CRF: '30', IMMICH_CONFIG_TRASH_ENABLED: 'false' } }),
      );

      const config = await sut.getAdminConfig();

      expect(config.ffmpeg.crf).toBe(30);
      expect(config.trash.enabled).toBe(false);
    });

    it('lets an environment variable win over the config file and the database', async () => {
      mocks.config.getEnv.mockReturnValue(
        mockEnvData({ configFile: 'immich-config.json', configOverrides: { IMMICH_CONFIG_FFMPEG_CRF: '35' } }),
      );
      mocks.systemMetadata.get.mockResolvedValue({ ffmpeg: { crf: 25 } });
      mocks.systemMetadata.readFile.mockResolvedValue(JSON.stringify({ ffmpeg: { crf: 30 } }));

      const config = await sut.getAdminConfig();

      expect(config.ffmpeg.crf).toBe(35);
    });

    it('sets every property from its environment variable', async () => {
      const configOverrides = Object.fromEntries(
        configFields.map(({ key }) => {
          const value = get(defaults, key);
          const serialized = typeof value === 'object' ? JSON.stringify(value) : String(value);
          return [`IMMICH_CONFIG_${snakeCase(key).toUpperCase()}`, serialized];
        }),
      );
      mocks.config.getEnv.mockReturnValue(mockEnvData({ configOverrides }));
      mocks.systemMetadata.get.mockResolvedValue(partialConfig);

      const config = await sut.getAdminConfig();

      expect(Object.keys(configOverrides)).toHaveLength(configFields.length);
      expect(config).toEqual(defaults);
      expect(mocks.logger.warn).not.toHaveBeenCalled();
    });

    const codecs = { variable: 'IMMICH_CONFIG_FFMPEG_ACCEPTED_VIDEO_CODECS', path: 'ffmpeg.acceptedVideoCodecs' };
    const urls = { variable: 'IMMICH_CONFIG_MACHINE_LEARNING_URLS', path: 'machineLearning.urls' };
    it.each([
      { ...codecs, value: 'h264, hevc,', expected: ['h264', 'hevc'] },
      { ...codecs, value: '["h264","hevc"]', expected: ['h264', 'hevc'] },
      { ...urls, value: 'http://ml:3003', expected: ['http://ml:3003'] },
    ])('decodes $variable=$value as an array', async ({ variable, path, value, expected }) => {
      mocks.config.getEnv.mockReturnValue(mockEnvData({ configOverrides: { [variable]: value } }));

      const config = await sut.getAdminConfig();

      expect(get(config, path)).toEqual(expected);
    });

    it.each(['123', '"123"'])('keeps %s as is for a string property', async (value) => {
      mocks.config.getEnv.mockReturnValue(mockEnvData({ configOverrides: { IMMICH_CONFIG_OAUTH_CLIENT_ID: value } }));

      const config = await sut.getAdminConfig();

      expect(config.oauth.clientId).toBe(value);
    });

    it.each([
      { variable: 'IMMICH_CONFIG_USER_DELETE_DELAY', value: '0', reason: 'Too small: expected number to be >=1' },
      { variable: 'IMMICH_CONFIG_FFMPEG_CRF', value: '99', reason: 'Too big: expected number to be <=51' },
      { variable: 'IMMICH_CONFIG_FFMPEG_CRF', value: 'abc', reason: 'Invalid input: expected number, received NaN' },
      {
        variable: 'IMMICH_CONFIG_FFMPEG_ACCEPTED_VIDEO_CODECS',
        value: 'h264,nope',
        reason: '[1] Invalid option: expected one of "h264"|"hevc"|"vp9"|"av1"',
      },
      {
        variable: 'IMMICH_CONFIG_TRASH_ENABLED',
        value: 'yes',
        reason: 'Invalid input: expected boolean, received string',
      },
    ])('throws for an invalid $variable=$value', async ({ variable, value, reason }) => {
      mocks.config.getEnv.mockReturnValue(mockEnvData({ configOverrides: { [variable]: value } }));

      await expect(sut.getAdminConfig()).rejects.toThrow(
        new Error(`Invalid config environment variables:\n  ${variable}=${value}: ${reason}`),
      );
    });

    it('decodes environment variables when a database value is invalid', async () => {
      mocks.config.getEnv.mockReturnValue(mockEnvData({ configOverrides: { IMMICH_CONFIG_TRASH_ENABLED: 'false' } }));
      mocks.systemMetadata.get.mockResolvedValue({ user: { deleteDelay: 0 } });

      const config = await sut.getAdminConfig();

      expect(config.trash.enabled).toBe(false);
    });

    it('warns for an unknown environment variable', async () => {
      mocks.config.getEnv.mockReturnValue(mockEnvData({ configOverrides: { IMMICH_CONFIG_NOPE: '1' } }));

      await sut.getAdminConfig();

      expect(mocks.logger.warn).toHaveBeenCalledWith('Unknown configuration environment variable: IMMICH_CONFIG_NOPE');
    });

    it('should drop and log an invalid database value', async () => {
      mocks.systemMetadata.get.mockResolvedValue({ user: { deleteDelay: 0 }, trash: { days: 10 } });

      const config = await sut.getAdminConfig();

      expect(config.user.deleteDelay).toBe(7);
      expect(config.trash.days).toBe(10);
      expect(mocks.logger.warn).toHaveBeenCalledWith(
        'Ignoring invalid database config:\n  user.deleteDelay=0: Too small: expected number to be >=1',
      );
      expect(mocks.logger.error).not.toHaveBeenCalled();
    });

    it('should drop an invalid database value with a config file', async () => {
      mocks.config.getEnv.mockReturnValue(mockEnvData({ configFile: 'immich-config.json' }));
      mocks.systemMetadata.get.mockResolvedValue({ user: { deleteDelay: 0 } });
      mocks.systemMetadata.readFile.mockResolvedValue(JSON.stringify({ trash: { days: 10 } }));

      const config = await sut.getAdminConfig();

      expect(config.user.deleteDelay).toBe(7);
      expect(config.trash.days).toBe(10);
    });

    it('should throw for an invalid config file value', async () => {
      mocks.config.getEnv.mockReturnValue(mockEnvData({ configFile: 'immich-config.json' }));
      mocks.systemMetadata.get.mockResolvedValue({ user: { deleteDelay: 15 } });
      mocks.systemMetadata.readFile.mockResolvedValue(JSON.stringify({ ffmpeg: { crf: 99 } }));

      await expect(sut.getAdminConfig()).rejects.toThrow(
        new Error('Invalid config file immich-config.json:\n  ffmpeg.crf=99: Too big: expected number to be <=51'),
      );
    });

    it('masks a secret in a config file error', async () => {
      mocks.config.getEnv.mockReturnValue(mockEnvData({ configFile: 'immich-config.json' }));
      mocks.systemMetadata.readFile.mockResolvedValue(
        JSON.stringify({ notifications: { smtp: { transport: { password: 5 } } } }),
      );

      await expect(sut.getAdminConfig()).rejects.toThrow(
        new Error(
          'Invalid config file immich-config.json:\n  notifications.smtp.transport.password=****: Invalid input: expected string, received number',
        ),
      );
    });

    it('truncates a long value in a config file error', async () => {
      mocks.config.getEnv.mockReturnValue(mockEnvData({ configFile: 'immich-config.json' }));
      mocks.systemMetadata.readFile.mockResolvedValue(JSON.stringify({ ffmpeg: { crf: 'x'.repeat(200) } }));

      await expect(sut.getAdminConfig()).rejects.toThrow(
        new Error(
          `Invalid config file immich-config.json:\n  ffmpeg.crf="${'x'.repeat(99)}…: Invalid input: expected number, received NaN`,
        ),
      );
    });

    it('throws for an invalid combination of config file values', async () => {
      mocks.config.getEnv.mockReturnValue(mockEnvData({ configFile: 'immich-config.json' }));
      mocks.systemMetadata.readFile.mockResolvedValue(
        JSON.stringify({
          passkey: { domain: 'https://immich.example', additionalDomains: ['https://immich.example'] },
        }),
      );

      await expect(sut.getAdminConfig()).rejects.toThrow(
        new Error(
          'Invalid config:\n  passkey: The passkey domain is always allowed and must not be listed as an additional domain',
        ),
      );
    });

    it('should keep defaults when a partial supplies an empty object for a populated section', async () => {
      // Guards the deliberate asymmetry: emptyObjectsAsLeaves is used only for the DEFAULTS enumeration,
      // never for the user-supplied partial. An empty object in the partial must not wipe a populated
      // default section, and must not be reported as an unknown key.
      mocks.systemMetadata.get.mockResolvedValue({ machineLearning: {} });

      const result = await sut.getAdminConfig();

      expect(result.machineLearning).toEqual(defaults.machineLearning);
      expect(mocks.logger.warn).not.toHaveBeenCalled();
    });

    it('should default missing classification faceExclusion to off', () => {
      const result = AdminConfigDto.schema.parse({
        ...defaults,
        classification: {
          enabled: true,
          categories: [
            {
              name: 'Nature',
              prompts: ['a landscape photo'],
              similarity: 0.28,
              action: 'tag',
              enabled: true,
            },
          ],
        },
      });

      expect(result.classification.categories[0].faceExclusion).toBe('off');
    });

    it('should accept low classification similarity thresholds', () => {
      const result = AdminConfigDto.schema.parse({
        ...defaults,
        classification: {
          enabled: true,
          categories: [
            {
              name: 'Cars',
              prompts: ['a car photo'],
              similarity: 0.01,
              action: 'tag',
              enabled: true,
            },
          ],
        },
      });

      expect(result.classification.categories[0].similarity).toBe(0.01);
    });

    it('should accept all classification faceExclusion modes', () => {
      const result = AdminConfigDto.schema.parse({
        ...defaults,
        classification: {
          enabled: true,
          categories: [
            {
              name: 'Any Assigned Face',
              prompts: ['a test prompt'],
              similarity: 0.28,
              action: 'tag',
              enabled: true,
              faceExclusion: 'any_assigned_face',
            },
            {
              name: 'Named People',
              prompts: ['a test prompt'],
              similarity: 0.28,
              action: 'tag',
              enabled: true,
              faceExclusion: 'named_people',
            },
            {
              name: 'Named Visible People',
              prompts: ['a test prompt'],
              similarity: 0.28,
              action: 'tag',
              enabled: true,
              faceExclusion: 'named_visible_people',
            },
          ],
        },
      });

      expect(result.classification.categories.map((category) => category.faceExclusion)).toEqual([
        'any_assigned_face',
        'named_people',
        'named_visible_people',
      ]);
    });

    it('should load the config from a json file', async () => {
      mocks.config.getEnv.mockReturnValue(mockEnvData({ configFile: 'immich-config.json' }));
      mocks.systemMetadata.readFile.mockResolvedValue(JSON.stringify(partialConfig));

      await expect(sut.getAdminConfig()).resolves.toEqual(updatedConfig);

      expect(mocks.systemMetadata.readFile).toHaveBeenCalledWith('immich-config.json');
    });

    it('should transform booleans', async () => {
      mocks.config.getEnv.mockReturnValue(mockEnvData({ configFile: 'immich-config.json' }));
      mocks.systemMetadata.readFile.mockResolvedValue(JSON.stringify({ ffmpeg: { twoPass: 'false' } }));

      await expect(sut.getAdminConfig()).resolves.toMatchObject({
        ffmpeg: expect.objectContaining({ twoPass: false }),
      });
    });

    it('should transform numbers', async () => {
      mocks.config.getEnv.mockReturnValue(mockEnvData({ configFile: 'immich-config.json' }));
      mocks.systemMetadata.readFile.mockResolvedValue(JSON.stringify({ ffmpeg: { threads: '42' } }));

      await expect(sut.getAdminConfig()).resolves.toMatchObject({
        ffmpeg: expect.objectContaining({ threads: 42 }),
      });
    });

    it('should accept the Data Saver video settings from a config file, keeping defaults for the rest', async () => {
      mocks.config.getEnv.mockReturnValue(mockEnvData({ configFile: 'immich-config.json' }));
      mocks.systemMetadata.readFile.mockResolvedValue(
        JSON.stringify({ ffmpeg: { dataSaver: { enabled: true, maxBitrate: '800k' } } }),
      );

      await expect(sut.getAdminConfig()).resolves.toMatchObject({
        ffmpeg: expect.objectContaining({
          dataSaver: { enabled: true, targetVideoCodec: 'hevc', targetResolution: '720', maxBitrate: '800k' },
        }),
      });
    });

    it('should refuse a config file with an invalid Data Saver bitrate cap', async () => {
      mocks.config.getEnv.mockReturnValue(mockEnvData({ configFile: 'immich-config.json' }));
      mocks.systemMetadata.readFile.mockResolvedValue(
        JSON.stringify({ ffmpeg: { dataSaver: { enabled: true, maxBitrate: '1.5 Mbit/s' } } }),
      );

      await expect(sut.getAdminConfig()).rejects.toThrow('ffmpeg.dataSaver.maxBitrate');
    });

    it('should accept storageUsage from a config file', async () => {
      mocks.config.getEnv.mockReturnValue(mockEnvData({ configFile: 'immich-config.json' }));
      mocks.systemMetadata.readFile.mockResolvedValue(JSON.stringify({ storageUsage: { includeDerivatives: true } }));

      const config = await sut.getConfig({ withCache: false });

      expect(config.storageUsage.includeDerivatives).toBe(true);
    });

    it('should default generated memory settings', async () => {
      mocks.systemMetadata.get.mockResolvedValue({});

      await expect(sut.getAdminConfig()).resolves.toMatchObject({
        memories: { retentionDays: 365, birthday: true, recentTrips: true },
      });
    });

    it('should default the per-type memory availability map to empty', async () => {
      mocks.systemMetadata.get.mockResolvedValue({});

      await expect(sut.getAdminConfig()).resolves.toMatchObject({
        memories: { types: {} },
      });
    });

    it('should default themeMaxDistance to 0.75', async () => {
      mocks.systemMetadata.get.mockResolvedValue({});

      await expect(sut.getAdminConfig()).resolves.toMatchObject({
        memories: { themeMaxDistance: 0.75 },
      });
    });

    it('should default personThrowbackDormancyMonths to 6', async () => {
      mocks.systemMetadata.get.mockResolvedValue({});

      await expect(sut.getAdminConfig()).resolves.toMatchObject({
        memories: { personThrowbackDormancyMonths: 6 },
      });
    });

    it('should accept a per-type memory availability override', async () => {
      mocks.systemMetadata.get.mockResolvedValue({ memories: { types: { recent_trip: false } } });

      const result = await sut.getAdminConfig();

      expect(result.memories.types).toEqual({ recent_trip: false });
    });

    it('should not warn about unknown keys for the default per-type memory availability map', async () => {
      mocks.systemMetadata.get.mockResolvedValue({});

      await sut.getAdminConfig();

      expect(mocks.logger.warn).not.toHaveBeenCalled();
    });

    it('should load a populated per-type memory availability map without dropping entries', async () => {
      const types = buildAlternatingMemoryTypes();
      mocks.systemMetadata.get.mockResolvedValue({ memories: { types } });

      const result = await sut.getAdminConfig();

      expect(result.memories.types).toEqual(types);
    });

    it('should not warn about unknown keys when per-type memory overrides are set', async () => {
      // the populated case is the one `emptyObjectsAsLeaves` exists for: without it the defaults
      // enumeration never yields `memories.types`, so the stored overrides survive the unknown-key
      // pruning in buildConfig and get reported as unknown configuration.
      mocks.systemMetadata.get.mockResolvedValue({ memories: { types: { on_this_day: false, themed: true } } });

      await sut.getAdminConfig();

      expect(mocks.logger.warn).not.toHaveBeenCalled();
    });

    it('should report an unknown memories key without reporting per-type override keys as unknown', async () => {
      // `notARealSetting` is deliberately off-schema, hence the cast
      mocks.systemMetadata.get.mockResolvedValue({
        memories: { types: { on_this_day: false }, notARealSetting: true },
      } as unknown as DeepPartial<SystemConfig>);

      await sut.getAdminConfig();

      expect(mocks.logger.warn).toHaveBeenCalledWith(expect.stringContaining('"notARealSetting"'));
      expect(mocks.logger.warn).not.toHaveBeenCalledWith(expect.stringContaining('"on_this_day"'));
    });

    it('should accept zero generated memory retention from a config file', async () => {
      mocks.config.getEnv.mockReturnValue(mockEnvData({ configFile: 'immich-config.json' }));
      mocks.systemMetadata.readFile.mockResolvedValue(JSON.stringify({ memories: { retentionDays: 0 } }));

      await expect(sut.getAdminConfig()).resolves.toMatchObject({
        memories: { retentionDays: 0 },
      });
    });

    it('should accept disabled generated memory rules from a config file', async () => {
      mocks.config.getEnv.mockReturnValue(mockEnvData({ configFile: 'immich-config.json' }));
      mocks.systemMetadata.readFile.mockResolvedValue(
        JSON.stringify({ memories: { birthday: false, recentTrips: false } }),
      );

      await expect(sut.getAdminConfig()).resolves.toMatchObject({
        memories: { birthday: false, recentTrips: false },
      });
    });

    it('should accept valid cron expressions', async () => {
      mocks.config.getEnv.mockReturnValue(mockEnvData({ configFile: 'immich-config.json' }));
      mocks.systemMetadata.readFile.mockResolvedValue(
        JSON.stringify({ library: { scan: { cronExpression: '0 0 */3 * *' } } }),
      );

      await expect(sut.getAdminConfig()).resolves.toMatchObject({
        library: {
          scan: {
            enabled: true,
            cronExpression: '0 0 */3 * *',
          },
        },
      });
    });

    it('should accept cron expressions with wildcard steps', async () => {
      mocks.config.getEnv.mockReturnValue(mockEnvData({ configFile: 'immich-config.json' }));
      mocks.systemMetadata.readFile.mockResolvedValue(
        JSON.stringify({ library: { scan: { cronExpression: '0 */6 * * *' } } }),
      );

      await expect(sut.getAdminConfig()).resolves.toMatchObject({
        library: {
          scan: {
            enabled: true,
            cronExpression: '0 */6 * * *',
          },
        },
      });
    });

    it('should reject an invalid issuer URL', async () => {
      mocks.config.getEnv.mockReturnValue(mockEnvData({ configFile: 'immich-config.json' }));
      mocks.systemMetadata.readFile.mockResolvedValue(JSON.stringify({ oauth: { issuerUrl: 'accounts.google.com' } }));

      await expect(sut.getAdminConfig()).rejects.toThrow(
        'oauth.issuerUrl="accounts.google.com": Issuer URL must be an empty string or a valid URL',
      );
    });

    it('should reject invalid cron expressions', async () => {
      mocks.config.getEnv.mockReturnValue(mockEnvData({ configFile: 'immich-config.json' }));
      mocks.systemMetadata.readFile.mockResolvedValue(JSON.stringify({ library: { scan: { cronExpression: 'foo' } } }));

      await expect(sut.getAdminConfig()).rejects.toThrow('library.scan.cronExpression="foo": Invalid cron expression');
    });

    it('should log errors with the config file', async () => {
      mocks.config.getEnv.mockReturnValue(mockEnvData({ configFile: 'immich-config.json' }));

      mocks.systemMetadata.readFile.mockResolvedValue(`{ "ffmpeg2": true, "ffmpeg2": true }`);

      await expect(sut.getAdminConfig()).rejects.toBeInstanceOf(Error);

      expect(mocks.systemMetadata.readFile).toHaveBeenCalledWith('immich-config.json');
      expect(mocks.logger.error).toHaveBeenCalledTimes(2);
      expect(mocks.logger.error.mock.calls[0][0]).toEqual('Unable to load configuration file: immich-config.json');
      expect(mocks.logger.error.mock.calls[1][0].toString()).toEqual(
        expect.stringContaining('YAMLException: duplicated mapping key (1:21)'),
      );
    });

    it('should load the config from a yaml file', async () => {
      mocks.config.getEnv.mockReturnValue(mockEnvData({ configFile: 'immich-config.yaml' }));
      const partialConfig = `
        ffmpeg:
          crf: 30
        oauth:
          autoLaunch: true
        memories:
          retentionDays: 0
        trash:
          days: 10
        user:
          deleteDelay: 15
      `;
      mocks.systemMetadata.readFile.mockResolvedValue(partialConfig);

      await expect(sut.getAdminConfig()).resolves.toEqual(updatedConfig);

      expect(mocks.systemMetadata.readFile).toHaveBeenCalledWith('immich-config.yaml');
    });

    it('should accept an empty configuration file', async () => {
      mocks.config.getEnv.mockReturnValue(mockEnvData({ configFile: 'immich-config.json' }));
      mocks.systemMetadata.readFile.mockResolvedValue(JSON.stringify({}));

      await expect(sut.getAdminConfig()).resolves.toEqual(defaults);

      expect(mocks.systemMetadata.readFile).toHaveBeenCalledWith('immich-config.json');
    });

    it('should auto-add targetAudioCodec to acceptedAudioCodecs if not present', async () => {
      mocks.config.getEnv.mockReturnValue(mockEnvData({ configFile: 'immich-config.json' }));
      mocks.systemMetadata.readFile.mockResolvedValue(
        JSON.stringify({
          ffmpeg: {
            targetAudioCodec: AudioCodec.Aac,
            acceptedAudioCodecs: [AudioCodec.Mp3],
          },
        }),
      );

      const config = await sut.getAdminConfig();
      expect(config.ffmpeg.acceptedAudioCodecs).toContain(AudioCodec.Aac);
    });

    it('should allow underscores in the machine learning url', async () => {
      mocks.config.getEnv.mockReturnValue(mockEnvData({ configFile: 'immich-config.json' }));
      const partialConfig = { machineLearning: { urls: ['immich_machine_learning'] } };
      mocks.systemMetadata.readFile.mockResolvedValue(JSON.stringify(partialConfig));

      const config = await sut.getAdminConfig();
      expect(config.machineLearning.urls).toEqual(['immich_machine_learning']);
    });

    const externalDomainTests = [
      { should: 'with a trailing slash', externalDomain: 'https://demo.immich.app/' },
      { should: 'without a trailing slash', externalDomain: 'https://demo.immich.app' },
      { should: 'with a port', externalDomain: 'https://demo.immich.app:42', result: 'https://demo.immich.app:42' },
      {
        should: 'with basic auth',
        externalDomain: 'https://user:password@example.com:123',
        result: 'https://user:password@example.com:123',
      },
    ];

    for (const { should, externalDomain, result = 'https://demo.immich.app' } of externalDomainTests) {
      it(`should normalize an external domain ${should}`, async () => {
        mocks.config.getEnv.mockReturnValue(mockEnvData({ configFile: 'immich-config.json' }));
        const partialConfig = { server: { externalDomain } };
        mocks.systemMetadata.readFile.mockResolvedValue(JSON.stringify(partialConfig));

        const config = await sut.getAdminConfig();
        expect(config.server.externalDomain).toEqual(result);
      });
    }

    it('should warn for unknown options in yaml', async () => {
      mocks.config.getEnv.mockReturnValue(mockEnvData({ configFile: 'immich-config.yaml' }));
      const partialConfig = `
        unknownOption: true
      `;
      mocks.systemMetadata.readFile.mockResolvedValue(partialConfig);

      await sut.getAdminConfig();
      expect(mocks.logger.warn).toHaveBeenCalledWith(expect.stringContaining('Unknown keys found in file config: '));
    });

    it('should warn for unknown options in the database', async () => {
      mocks.systemMetadata.get.mockResolvedValue({ unknownOption: true } as never);

      await sut.getAdminConfig();
      expect(mocks.logger.warn).toHaveBeenCalledWith(
        expect.stringContaining('Unknown keys found in database config: '),
      );
    });

    const tests = [
      {
        should: 'validate numbers',
        config: { ffmpeg: { crf: 'not-a-number' } },
        throws: 'ffmpeg.crf="not-a-number": Invalid input: expected number, received NaN',
      },
      {
        should: 'validate booleans',
        config: { oauth: { enabled: 'invalid' } },
        throws: 'oauth.enabled="invalid": Invalid input: expected boolean, received string',
      },
      {
        should: 'validate enums',
        config: { ffmpeg: { transcode: 'unknown' } },
        throws: 'ffmpeg.transcode="unknown": Invalid option: expected one of',
      },
      {
        should: 'validate generated memory retention',
        config: { memories: { retentionDays: -1 } },
        throws: 'memories.retentionDays=-1: Too small: expected number to be >=0',
      },
      {
        should: 'validate generated memory rule flags',
        config: { memories: { birthday: 'invalid' } },
        throws: 'memories.birthday="invalid": Invalid input: expected boolean, received string',
      },
      {
        should: 'validate required oauth fields',
        config: { oauth: { enabled: true } },
        check: (c: SystemConfig) => expect(c.oauth.enabled).toBe(true),
      },
      { should: 'warn for top level unknown options', warn: true, config: { unknownOption: true } },
      { should: 'warn for nested unknown options', warn: true, config: { ffmpeg: { unknownOption: true } } },
    ];

    for (const test of tests) {
      it(`should ${test.should}`, async () => {
        mocks.config.getEnv.mockReturnValue(mockEnvData({ configFile: 'immich-config.json' }));
        mocks.systemMetadata.readFile.mockResolvedValue(JSON.stringify(test.config));

        if (test.throws) {
          await expect(sut.getAdminConfig()).rejects.toThrow(test.throws);
        } else if (test.warn) {
          await sut.getAdminConfig();
          expect(mocks.logger.warn).toHaveBeenCalledWith(
            expect.stringContaining('Unknown keys found in file config: '),
          );
        } else {
          const config = await sut.getAdminConfig();
          test.check!(config);
        }
      });
    }
  });

  describe('updateConfig', () => {
    it('should update the config and emit an event', async () => {
      mocks.systemMetadata.get.mockResolvedValue(partialConfig);
      await expect(sut.updateAdminConfig(updatedConfig)).resolves.toEqual(updatedConfig);
      expect(mocks.event.emit).toHaveBeenCalledWith(
        'ConfigUpdate',
        expect.objectContaining({ oldConfig: expect.any(Object), newConfig: updatedConfig }),
      );
    });

    it('should persist disabled generated memory rules', async () => {
      const store = useMetadataStore(mocks);
      const config = structuredClone(defaults);
      config.memories.birthday = false;
      config.memories.recentTrips = false;

      await expect(sut.updateAdminConfig(config)).resolves.toMatchObject({
        memories: { birthday: false, recentTrips: false },
      });
      expect(store.partial).toEqual({ memories: { birthday: false, recentTrips: false } });
    });

    it('should persist per-type memory availability overrides', async () => {
      const store = useMetadataStore(mocks);
      const config = structuredClone(defaults);
      config.memories.types = { recent_trip: false };

      await expect(sut.updateAdminConfig(config)).resolves.toMatchObject({
        memories: { types: { recent_trip: false } },
      });
      expect(store.partial).toEqual({ memories: { types: { recent_trip: false } } });
    });

    it('should persist every per-type memory availability override and read them all back', async () => {
      const store = useMetadataStore(mocks);
      const types = buildAlternatingMemoryTypes();
      const config = structuredClone(defaults);
      config.memories.types = types;

      const result = await sut.updateAdminConfig(config);

      expect(store.partial).toEqual({ memories: { types } });
      expect(result.memories.types).toEqual(types);

      const reloaded = await sut.getAdminConfig();
      expect(reloaded.memories.types).toEqual(types);
    });

    it('should persist per-type overrides alongside non-default sibling memory settings', async () => {
      const store = useMetadataStore(mocks);
      const config = structuredClone(defaults);
      config.memories.types = { themed: false, person_throwback: false };
      config.memories.themeMaxDistance = 0.4;
      config.memories.personThrowbackDormancyMonths = 18;

      await sut.updateAdminConfig(config);

      expect(store.partial).toEqual({
        memories: {
          types: { themed: false, person_throwback: false },
          themeMaxDistance: 0.4,
          personThrowbackDormancyMonths: 18,
        },
      });
    });

    it('should not persist the per-type map while it is left at its empty default', async () => {
      const store = useMetadataStore(mocks);
      const config = structuredClone(defaults);
      config.memories.themeMaxDistance = 0.4;
      config.memories.personThrowbackDormancyMonths = 18;

      await sut.updateAdminConfig(config);

      expect(store.partial).toEqual({
        memories: { themeMaxDistance: 0.4, personThrowbackDormancyMonths: 18 },
      });
    });

    it('should keep an earlier per-type override when a second type is toggled off', async () => {
      const store = useMetadataStore(mocks);

      const first = structuredClone(defaults);
      first.memories.types = { themed: false };
      await sut.updateAdminConfig(first);

      // the admin UI re-reads the config and PUTs it back with one more type toggled
      const loaded = await sut.getAdminConfig();
      expect(loaded.memories.types).toEqual({ themed: false });

      const second = structuredClone(defaults);
      second.memories.types = { ...loaded.memories.types, person_throwback: false };
      const result = await sut.updateAdminConfig(second);

      expect(store.partial).toEqual({ memories: { types: { themed: false, person_throwback: false } } });
      expect(result.memories.types).toEqual({ themed: false, person_throwback: false });
    });

    it('should drop the per-type map from the stored partial when it is reset to the default', async () => {
      const store = useMetadataStore(mocks);

      const overridden = structuredClone(defaults);
      overridden.memories.types = { themed: false };
      await sut.updateAdminConfig(overridden);
      expect(store.partial).toEqual({ memories: { types: { themed: false } } });

      await sut.updateAdminConfig(structuredClone(defaults));

      expect(store.partial).toEqual({});
    });

    it('should tell every admin', async () => {
      const adminIds = mockAdmins(mocks.user);
      mocks.systemMetadata.get.mockResolvedValue(partialConfig);

      await sut.updateAdminConfig(updatedConfig);

      expectResourceEvents(mocks, { userIds: adminIds, changed: [Resource.adminConfig()] });
    });

    it('rejects a change to a property set by the config file', async () => {
      mocks.config.getEnv.mockReturnValue(mockEnvData({ configFile: 'immich-config.json' }));
      mocks.systemMetadata.readFile.mockResolvedValue(JSON.stringify({ ffmpeg: { crf: 30 } }));

      const promise = sut.updateAdminConfig(defaults);

      await expect(promise).rejects.toBeInstanceOf(BadRequestException);
      await expect(promise).rejects.toThrow('ffmpeg.crf');
      expect(mocks.systemMetadata.set).not.toHaveBeenCalled();
      expect(mocks.resource.send).not.toHaveBeenCalled();
    });

    it('names every locked property that changed', async () => {
      mocks.config.getEnv.mockReturnValue(
        mockEnvData({ configFile: 'immich-config.json', configOverrides: { IMMICH_CONFIG_TRASH_DAYS: '10' } }),
      );
      mocks.systemMetadata.readFile.mockResolvedValue(JSON.stringify({ ffmpeg: { crf: 30 } }));

      await expect(sut.updateAdminConfig(defaults)).rejects.toThrow(
        'Cannot update properties set by the config file or an environment variable: ffmpeg.crf, trash.days',
      );
    });

    it('rejects a logging change while IMMICH_CONFIG_LOGGING_LEVEL is set', async () => {
      mocks.config.getEnv.mockReturnValue(mockEnvData({ configOverrides: { IMMICH_CONFIG_LOGGING_LEVEL: 'verbose' } }));
      const config = await sut.getAdminConfig();

      const promise = sut.updateAdminConfig({ ...config, logging: { ...config.logging, level: LogLevel.Debug } });

      await expect(promise).rejects.toBeInstanceOf(BadRequestException);
      await expect(promise).rejects.toThrow('logging.level');
      expect(mocks.systemMetadata.set).not.toHaveBeenCalled();
    });

    it('saves other properties while a config file is in use', async () => {
      mocks.config.getEnv.mockReturnValue(mockEnvData({ configFile: 'immich-config.json' }));
      mocks.systemMetadata.readFile.mockResolvedValue(JSON.stringify({ ffmpeg: { crf: 30 } }));
      const config = await sut.getAdminConfig();

      await sut.updateAdminConfig({ ...config, trash: { ...config.trash, days: 10 } });

      expect(mocks.systemMetadata.set).toHaveBeenCalledWith(SystemMetadataKey.SystemConfig, { trash: { days: 10 } });
    });

    it.each([
      { source: 'the config file', env: { configFile: 'immich-config.json' } },
      { source: 'an environment variable', env: { configOverrides: { IMMICH_CONFIG_FFMPEG_CRF: '30' } } },
    ])('keeps a database value shadowed by $source', async ({ env }) => {
      mocks.config.getEnv.mockReturnValue(mockEnvData(env));
      mocks.systemMetadata.get.mockResolvedValue({ ffmpeg: { crf: 25 } });
      mocks.systemMetadata.readFile.mockResolvedValue(JSON.stringify({ ffmpeg: { crf: 30 } }));
      const config = await sut.getAdminConfig();

      await sut.updateAdminConfig({ ...config, trash: { ...config.trash, days: 10 } });

      expect(mocks.systemMetadata.set).toHaveBeenCalledWith(SystemMetadataKey.SystemConfig, {
        ffmpeg: { crf: 25 },
        trash: { days: 10 },
      });
    });
  });

  describe('getAdminConfigFields', () => {
    it('reports a property set by an environment variable as locked', async () => {
      mocks.config.getEnv.mockReturnValue(mockEnvData({ configOverrides: { IMMICH_CONFIG_FFMPEG_CRF: '35' } }));
      mocks.systemMetadata.get.mockResolvedValue({ ffmpeg: { crf: 25 } });

      const fields = await sut.getAdminConfigFields();

      expect(fields.find(({ key }) => key === 'ffmpeg.crf')).toEqual({
        key: 'ffmpeg.crf',
        envName: 'IMMICH_CONFIG_FFMPEG_CRF',
        value: 35,
        sources: [
          { source: ConfigSource.Default, value: 23 },
          { source: ConfigSource.Database, value: 25 },
          { source: ConfigSource.Env, value: 35 },
        ],
        isEditable: false,
      });
    });

    it('reports an untouched property as editable', async () => {
      mocks.systemMetadata.get.mockResolvedValue({});

      const fields = await sut.getAdminConfigFields();

      expect(fields.find(({ key }) => key === 'trash.days')).toEqual({
        key: 'trash.days',
        envName: 'IMMICH_CONFIG_TRASH_DAYS',
        value: 30,
        sources: [{ source: ConfigSource.Default, value: 30 }],
        isEditable: true,
      });
    });
  });

  describe('onBootstrap', () => {
    it('warns about a deprecated environment variable', async () => {
      mocks.config.getEnv.mockReturnValue(
        mockEnvData({
          deprecatedConfigVariables: [{ name: 'IMMICH_LOG_LEVEL', replacement: 'IMMICH_CONFIG_LOGGING_LEVEL' }],
        }),
      );

      await sut.onBootstrap();

      expect(mocks.logger.warn).toHaveBeenCalledWith(
        'IMMICH_LOG_LEVEL is deprecated, use IMMICH_CONFIG_LOGGING_LEVEL instead',
      );
    });

    it('does not warn without deprecated environment variables', async () => {
      await sut.onBootstrap();

      expect(mocks.logger.warn).not.toHaveBeenCalled();
    });
  });

  describe('onBootstrap', () => {
    it('should emit ConfigInit event with the config', async () => {
      mocks.systemMetadata.get.mockResolvedValue({});

      await sut.onBootstrap();

      expect(mocks.event.emit).toHaveBeenCalledWith('ConfigInit', { newConfig: expect.any(Object) });
    });

    // IMMICH_MACHINE_LEARNING_PING_TIMEOUT and IMMICH_MACHINE_LEARNING_AVAILABILITY_BACKOFF_TIME
    // were removed outright upstream (PR #27802), so the deprecation-warning paths no longer
    // exist. The related tests were dropped alongside the env vars themselves.
  });

  describe('onShutdown', () => {
    it('should teardown machine learning repository', () => {
      sut.onShutdown();

      expect(mocks.machineLearning.teardown).toHaveBeenCalled();
    });
  });

  describe('onConfigInit', () => {
    it('should set log level from config when no env level is set', () => {
      mocks.config.getEnv.mockReturnValue(mockEnvData({}));

      sut.onConfigInit({
        newConfig: {
          ...defaults,
          logging: { enabled: true, level: LogLevel.Debug },
        },
      });

      expect(mocks.logger.setLogLevel).toHaveBeenCalledWith(LogLevel.Debug);
    });

    it('should set log level to false when logging is disabled', () => {
      mocks.config.getEnv.mockReturnValue(mockEnvData({}));

      sut.onConfigInit({
        newConfig: {
          ...defaults,
          logging: { enabled: false, level: LogLevel.Log },
        },
      });

      expect(mocks.logger.setLogLevel).toHaveBeenCalledWith(false);
    });

    it('should setup machine learning repository', () => {
      mocks.config.getEnv.mockReturnValue(mockEnvData({}));

      sut.onConfigInit({
        newConfig: defaults,
      });

      expect(mocks.machineLearning.setup).toHaveBeenCalledWith(defaults.machineLearning);
    });
  });

  describe('onConfigUpdate', () => {
    it('should call onConfigInit and clear the config cache', () => {
      mocks.config.getEnv.mockReturnValue(mockEnvData({}));

      sut.onConfigUpdate({
        newConfig: defaults,
        oldConfig: defaults,
      });

      expect(mocks.logger.setLogLevel).toHaveBeenCalled();
      expect(mocks.machineLearning.setup).toHaveBeenCalled();
    });
  });

  describe('updateConfig', () => {
    it('should throw a BadRequestException when validation fails', async () => {
      mocks.systemMetadata.get.mockResolvedValue({});
      mocks.event.emit.mockImplementation(((event: string) => {
        if (event === 'ConfigValidate') {
          throw new Error('Validation failed');
        }
        return undefined as any;
      }) as any);

      await expect(sut.updateAdminConfig(defaults)).rejects.toThrow(BadRequestException);
      expect(mocks.logger.warn).toHaveBeenCalled();
    });

    it('should wrap non-Error validation failures in a BadRequestException', async () => {
      mocks.systemMetadata.get.mockResolvedValue({});
      mocks.event.emit.mockImplementation(((event: string) => {
        if (event === 'ConfigValidate') {
          throw 'string error';
        }
        return undefined as any;
      }) as any);

      await expect(sut.updateAdminConfig(defaults)).rejects.toThrow(BadRequestException);
    });
  });

  describe('getCustomCss', () => {
    it('should return the default theme', async () => {
      await expect(sut.getCustomCss()).resolves.toEqual(defaults.theme.customCss);
    });

    it('should return custom CSS when set', async () => {
      mocks.systemMetadata.get.mockResolvedValue({ theme: { customCss: 'body { color: red; }' } });

      await expect(sut.getCustomCss()).resolves.toEqual('body { color: red; }');
    });
  });

  describe('storageUsage defaults', () => {
    it('should default the derivative toggle to off (upstream behavior)', async () => {
      const config = await sut.getConfig({ withCache: false });

      expect(config.storageUsage.includeDerivatives).toBe(false);
    });
  });
});
