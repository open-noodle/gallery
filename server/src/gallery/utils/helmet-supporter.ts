import type { HelmetOptions } from 'helmet';
import { supporterEnabled, supporterUrl } from 'src/gallery/utils/supporter-env.js';

/**
The supporter page's Give button is a form that posts to the checkout service on another origin, which the stock
policy (`form-action 'self'`) blocks. With the programme on, that one origin is added; otherwise the config is
returned unchanged.
*/
export const withSupporterFormAction = (config: HelmetOptions): HelmetOptions => {
  const csp = config.contentSecurityPolicy;
  if (!supporterEnabled() || !csp || typeof csp === 'boolean' || !csp.directives) {
    return config;
  }
  // server/helmet.json names no form-action, so helmet applies its default, 'self'.
  const current = csp.directives['form-action'];
  const sources = Array.isArray(current) ? current : ["'self'"];
  let origin: string;
  try {
    origin = new URL(supporterUrl()).origin;
  } catch {
    return config;
  }
  if (sources.includes(origin)) {
    return config;
  }
  return {
    ...config,
    contentSecurityPolicy: { ...csp, directives: { ...csp.directives, 'form-action': [...sources, origin] } },
  };
};
