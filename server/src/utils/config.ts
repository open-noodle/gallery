import AsyncLock from 'async-lock';
import { load as loadYaml } from 'js-yaml';
import { cloneDeep, get, isEmpty, isEqual, merge, set, snakeCase } from 'lodash-es';
import z from 'zod';
import { CONFIG_ENV_PREFIX, CONFIG_ERROR_VALUE_MAX_LENGTH, CONFIG_SECRET_KEYS } from 'src/constants.js';
import { AdminConfigDto, SystemConfig, configFields, defaults } from 'src/dtos/config.dto.js';
import { ConfigSource, DatabaseLock, SystemMetadataKey } from 'src/enum.js';
import {
  deriveSuggestionBand,
  foldLegacyFaceSuggestionConfig,
  migrateLegacyDatabaseBackupDestination,
  migrateLegacyPetDetectionModel,
} from 'src/gallery/utils/config-migrations.js';
import { applyGalleryPasskeyPolicy } from 'src/gallery/utils/passkeys.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import type { DeepPartial } from 'src/types.js';
import { unsetDeep } from 'src/utils/misc.js';

type RepoDeps = {
  configRepo: ConfigRepository;
  metadataRepo: SystemMetadataRepository;
  logger: LoggingRepository;
};

type ConfigField = { sources: { source: ConfigSource; value: unknown }[] };

type ResolvedConfig = { config: SystemConfig; fields: Record<string, ConfigField> };

const asyncLock = new AsyncLock();
let resolved: ResolvedConfig | null = null;
let lastUpdated: number | null = null;

export const clearConfigCache = () => {
  resolved = null;
  lastUpdated = null;
};

export const getConfig = async (repos: RepoDeps, options: { withCache: boolean }): Promise<SystemConfig> => {
  const { config } = await getResolvedConfig(repos, options);
  return config;
};

export const getResolvedConfig = async (
  repos: RepoDeps,
  { withCache }: { withCache: boolean },
): Promise<ResolvedConfig> => {
  if (!withCache || !resolved) {
    const timestamp = lastUpdated;
    await asyncLock.acquire(DatabaseLock[DatabaseLock.GetSystemConfig], async () => {
      if (timestamp !== lastUpdated) {
        return;
      }

      resolved = await buildConfig(repos);
      lastUpdated = Date.now();
    });
  }

  return resolved!;
};

export const getConfigEnvName = (key: string) => `${CONFIG_ENV_PREFIX}${snakeCase(key).toUpperCase()}`;

export const isLocked = ({ sources }: ConfigField) =>
  ![ConfigSource.Default, ConfigSource.Database].includes(sources.at(-1)!.source);

export const updateConfig = async (repos: RepoDeps, newConfig: SystemConfig): Promise<SystemConfig> => {
  const { metadataRepo } = repos;
  const { fields } = await getResolvedConfig(repos, { withCache: false });
  // get the difference between the new config and the default config
  const partialConfig: DeepPartial<SystemConfig> = {};
  for (const { key: property } of configFields) {
    if (isLocked(fields[property])) {
      const database = fields[property].sources.find(({ source }) => source === ConfigSource.Database);
      if (database) {
        set(partialConfig, property, database.value);
      }

      continue;
    }

    const newValue = get(newConfig, property);
    const isEmpty = [undefined, null, ''].includes(newValue);
    const defaultValue = get(defaults, property);
    const equal = newValue === defaultValue || isEqual(newValue, defaultValue);

    if (isEmpty || equal) {
      continue;
    }

    set(partialConfig, property, newValue);
  }

  await metadataRepo.set(SystemMetadataKey.SystemConfig, partialConfig);

  return getConfig(repos, { withCache: false });
};

const loadFromFile = async ({ metadataRepo, logger }: RepoDeps, filepath: string) => {
  try {
    const file = await metadataRepo.readFile(filepath);
    return loadYaml(file) as DeepPartial<SystemConfig>;
  } catch (error: Error | any) {
    logger.error(`Unable to load configuration file: ${filepath}`);
    logger.error(error);
    throw error;
  }
};

const buildConfig = async (repos: RepoDeps) => {
  const { configRepo, metadataRepo, logger } = repos;
  const { configFile, configOverrides } = configRepo.getEnv();

  const rawConfig = cloneDeep(defaults);
  const fields = Object.fromEntries(
    configFields.map(({ key }) => [key, { sources: [{ source: ConfigSource.Default, value: get(defaults, key) }] }]),
  );

  const databaseConfig = migrateLegacyDatabaseBackupDestination(
    foldLegacyFaceSuggestionConfig(await metadataRepo.get(SystemMetadataKey.SystemConfig)),
  );
  const databaseErrors = mergeLayer(repos, rawConfig, fields, databaseConfig, ConfigSource.Database);
  if (databaseErrors.length > 0) {
    logger.warn(['Ignoring invalid database config:', ...databaseErrors].join('\n'));
  }

  // Gallery: the pre-rename face-suggestion key and the legacy backup switch are folded in each stored layer before it merges, or it would be
  // reported as unknown and dropped (src/gallery/utils/config-migrations.ts).
  const fileConfig = configFile
    ? migrateLegacyDatabaseBackupDestination(foldLegacyFaceSuggestionConfig(await loadFromFile(repos, configFile)))
    : undefined;
  if (configFile) {
    const fileErrors = mergeLayer(repos, rawConfig, fields, fileConfig, ConfigSource.File);
    if (fileErrors.length > 0) {
      throw new Error([`Invalid config file ${configFile}:`, ...fileErrors].join('\n'));
    }
  }

  const { envConfig, envErrors } = decodeEnv(repos, configOverrides);
  if (envErrors.length > 0) {
    throw new Error(['Invalid config environment variables:', ...envErrors].join('\n'));
  }

  mergeLayer(repos, rawConfig, fields, envConfig, ConfigSource.Env);

  // Rewrite retired model names before validation so every consumer, including the
  // admin settings UI, sees the migrated value rather than a stale one.
  migrateLegacyPetDetectionModel(rawConfig);

  const result = AdminConfigDto.schema.safeParse(rawConfig);
  if (!result.success) {
    const messages = [
      'Invalid config:',
      ...result.error.issues.map(({ path, message }) => `  ${path.join('.')}: ${message}`),
    ];
    if (configFile) {
      throw new Error(messages.join('\n'));
    }

    logger.error('Validation error', messages);
  }

  const config = deriveSuggestionBand(
    merge({}, databaseConfig, fileConfig, envConfig),
    (result.success ? result.data : rawConfig) as SystemConfig,
    logger,
  );

  // The suggestion-band cross-field invariant (F35). `ConfigValidate` (person.service.ts) enforces the same rule
  // on the database-config path, but that event only fires from `updateSystemConfig`, which config-file mode
  // refuses outright — so a config file with an inverted band boots cleanly and silently disables the feature,
  // with no admin UI available to diagnose it. Deliberately NOT expressed as a Zod `.superRefine` on
  // FacialRecognitionConfigSchema/SystemConfigSchema: both are consumed by createZodDto and the OpenAPI
  // generator, and wrapping them turns them into a ZodEffects that can't be `.extend()`ed and may lose its
  // `.meta({ id })` — silently changing the generated spec. An explicit check here carries no such risk, and
  // reuses the same throw-vs-log split as the schema validation above.
  const { maxDistance: facialRecognitionMaxDistance, suggestions } = config.machineLearning.facialRecognition;
  if (suggestions.enabled && suggestions.maxDistance <= facialRecognitionMaxDistance) {
    const message = `Invalid system config: machineLearning.facialRecognition.suggestions.maxDistance (${suggestions.maxDistance}) must be greater than machineLearning.facialRecognition.maxDistance (${facialRecognitionMaxDistance}), otherwise no faces can ever be suggested.`;
    if (configFile) {
      throw new Error(message);
    }
    logger.error(message);
  }

  if (config.server.externalDomain.length > 0) {
    const domain = new URL(config.server.externalDomain);

    const externalDomain =
      domain.password && domain.username
        ? `${domain.protocol}//${domain.username}:${domain.password}@${domain.host}`
        : domain.origin;

    config.server.externalDomain = externalDomain;
  }

  if (!config.ffmpeg.acceptedVideoCodecs.includes(config.ffmpeg.targetVideoCodec)) {
    config.ffmpeg.acceptedVideoCodecs.push(config.ffmpeg.targetVideoCodec);
  }

  if (!config.ffmpeg.acceptedAudioCodecs.includes(config.ffmpeg.targetAudioCodec)) {
    config.ffmpeg.acceptedAudioCodecs.push(config.ffmpeg.targetAudioCodec);
  }

  applyGalleryPasskeyPolicy(config);

  return { config, fields };
};

const mergeLayer = (
  { logger }: RepoDeps,
  target: SystemConfig,
  fields: Record<string, ConfigField>,
  partial: unknown,
  layer: ConfigSource,
) => {
  const unknownKeys = cloneDeep(partial);
  for (const { key } of configFields) {
    unsetDeep(unknownKeys, key);
  }

  if (!isEmpty(unknownKeys)) {
    logger.warn(`Unknown keys found in ${layer} config: ${JSON.stringify(unknownKeys, null, 2)}`);
  }

  const errors: string[] = [];
  for (const { key, schema } of configFields) {
    const value = get(partial, key);
    if (value === undefined) {
      continue;
    }

    const result = schema.safeParse(value);
    if (result.success) {
      set(target, key, result.data);
      fields[key].sources.push({ source: layer, value: result.data });
    } else {
      errors.push(formatError({ name: key, key, value: JSON.stringify(value), issues: result.error.issues }));
    }
  }

  return errors;
};

const decodeEnv = ({ logger }: RepoDeps, configOverrides: Record<string, string>) => {
  const envConfig = {};
  const envErrors: string[] = [];
  const unknownVariables = new Set(Object.keys(configOverrides));

  for (const { key, schema } of configFields) {
    const variable = getConfigEnvName(key);
    const value = configOverrides[variable];
    unknownVariables.delete(variable);
    if (value === undefined) {
      continue;
    }

    const candidates = getEnvCandidates(value);
    const candidate = candidates.find((candidate) => schema.safeParse(candidate).success);
    if (candidate === undefined) {
      envErrors.push(formatError({ name: variable, key, value, issues: getEnvIssues(schema, candidates) }));
      continue;
    }

    set(envConfig, key, candidate);
  }

  for (const variable of unknownVariables) {
    logger.warn(`Unknown configuration environment variable: ${variable}`);
  }

  return { envConfig, envErrors };
};

const getEnvCandidates = (value: string): unknown[] => [
  value,
  ...parseJson(value),
  value
    .split(',')
    .map((item) => item.trim())
    .filter(Boolean),
];

const parseJson = (value: string) => {
  try {
    return [JSON.parse(value)];
  } catch {
    return [];
  }
};

const getEnvIssues = (schema: z.ZodType, candidates: unknown[]) => {
  const attempts = candidates.map((candidate) => schema.safeParse(candidate).error!.issues);
  return (
    attempts.find((issues) => issues.every(({ path, code }) => path.length > 0 || code !== 'invalid_type')) ??
    attempts[0]
  );
};

const formatError = (problem: { name: string; key: string; value: string; issues: z.core.$ZodIssue[] }) => {
  const reasons = problem.issues.map(({ path, message }) =>
    path.length > 0 ? `[${path.join('.')}] ${message}` : message,
  );
  return `  ${problem.name}=${formatValue(problem.key, problem.value)}: ${reasons.join('; ')}`;
};

const formatValue = (key: string, value: string) => {
  if (CONFIG_SECRET_KEYS.has(key)) {
    return '****';
  }

  return value.length > CONFIG_ERROR_VALUE_MAX_LENGTH ? `${value.slice(0, CONFIG_ERROR_VALUE_MAX_LENGTH)}…` : value;
};
