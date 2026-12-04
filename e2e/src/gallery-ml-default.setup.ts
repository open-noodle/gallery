import { getConfig, updateConfig } from '@immich/sdk';
import { asBearerAuth, utils } from 'src/utils.js';

/**
Gallery: the e2e server starts with machine learning off but not locked, so the smart search specs can switch it
on. Upstream locks it with `IMMICH_CONFIG_MACHINE_LEARNING_ENABLED` since immich-33636; before that, the variable only
set the default. `utils.resetDatabase` seeds the off default into the database after every reset, but each server
process (API and microservices) built its config at boot, from an empty database. Saving the seeded config once
through the API sends the config update that rebuilds both, before any spec runs.
*/
export default async function startWithMachineLearningOff() {
  utils.initSdk();
  await utils.resetDatabase();
  const admin = await utils.adminSetup();
  const headers = asBearerAuth(admin.accessToken);
  const config = await getConfig({ headers });
  if (config.machineLearning.enabled) {
    throw new Error('machine learning should be off after utils.resetDatabase');
  }
  await updateConfig({ adminConfigDto: config }, { headers });
  await utils.resetDatabase();
  await utils.disconnectDatabase();
}
