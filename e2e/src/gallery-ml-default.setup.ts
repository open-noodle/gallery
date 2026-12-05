import { getConfig, updateConfig } from '@immich/sdk';
import { setTimeout } from 'node:timers/promises';
import { asBearerAuth, utils } from 'src/utils.js';

/**
Gallery: the e2e server starts with machine learning off but not locked, so the smart search specs can switch it
on. Upstream locks it with `IMMICH_CONFIG_MACHINE_LEARNING_ENABLED` since immich-33636; before that, the variable only
set the default. `utils.resetDatabase` seeds the off default into the database after every reset, but each server
process (API and microservices) built its config at boot, from an empty database. Saving the seeded config once
through the API sends the config update that rebuilds both, before any spec runs.

Booting with machine learning on also sized `smart_search` for the default CLIP model, SigLIP2 (768) since
immich-33842, while the specs seed 512-d embeddings. `utils.resetDatabase` stores `ViT-B-32__openai` as the model, and
switching smart search on once with it sizes the column back to 512. Specs that switch smart search on keep that model:
switching on with another one resizes the column or deletes every embedding.
*/
const CLIP_MODEL = 'ViT-B-32__openai';
const CLIP_DIMENSIONS = 512;

const embeddingDimensions = async () => {
  const db = await utils.connectDatabase();
  const { rows } = await db.query<{ dimensions: number }>(
    `SELECT atttypmod AS dimensions FROM pg_attribute WHERE attrelid = 'smart_search'::regclass AND attname = 'embedding'`,
  );
  return rows[0]?.dimensions;
};

export default async function startWithMachineLearningOff() {
  utils.initSdk();
  await utils.resetDatabase();
  const admin = await utils.adminSetup();
  const headers = asBearerAuth(admin.accessToken);
  const config = await getConfig({ headers });
  if (config.machineLearning.enabled || config.machineLearning.clip.modelName !== CLIP_MODEL) {
    throw new Error(`utils.resetDatabase should store machine learning off with ${CLIP_MODEL}`);
  }

  const clip = { ...config.machineLearning.clip, enabled: true };
  await updateConfig(
    { adminConfigDto: { ...config, machineLearning: { ...config.machineLearning, enabled: true, clip } } },
    { headers },
  );
  for (let attempt = 0; (await embeddingDimensions()) !== CLIP_DIMENSIONS; attempt++) {
    if (attempt >= 50) {
      throw new Error(`smart_search.embedding is ${await embeddingDimensions()}-d, expected ${CLIP_DIMENSIONS}`);
    }
    await setTimeout(200);
  }

  await updateConfig({ adminConfigDto: config }, { headers });
  await utils.resetDatabase();
  await utils.disconnectDatabase();
}
