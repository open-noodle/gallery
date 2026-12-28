import { createServer } from 'node:http';
import { immichVersion, serverVersion } from 'src/constants.js';
import { ImmichWorker } from 'src/enum.js';
import { DatabaseBlock, checkDatabaseCompatibility } from 'src/gallery/utils/database-compatibility.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';

const SWITCH_GUIDE = 'https://docs.opennoodle.de/guides/switch-to-gallery#check-your-immich-version-first';
const ROLLBACK_GUIDE = 'https://docs.opennoodle.de/install/upgrading#rolling-back-to-an-earlier-release';

type Explanation = { facts: string[]; steps: string[]; link: { text: string; url: string } };

const explain = ({ reason, hasGalleryData, lastImmichVersion }: DatabaseBlock): Explanation => {
  if (reason === 'newer-gallery') {
    return {
      facts: [`Your database was last used by a newer Gallery release than this one (${serverVersion}).`],
      steps: [
        'Set IMMICH_VERSION back to the Gallery version you used before, then run: docker compose up -d',
        'To stay on this older release, follow the rollback guide first.',
      ],
      link: { text: 'How to roll back Gallery', url: ROLLBACK_GUIDE },
    };
  }

  const immich = lastImmichVersion ? `Immich ${lastImmichVersion}` : 'a newer Immich version';
  const facts = [
    `Your database was last used by ${immich}.`,
    `This Gallery release (${serverVersion}) is built on Immich ${immichVersion}. It has not caught up with the newer database format yet.`,
  ];
  const link = { text: 'Which Gallery release supports your Immich version', url: SWITCH_GUIDE };
  if (hasGalleryData) {
    return {
      facts,
      steps: [
        `Start ${immich} again on this database, and wait for the Gallery release that supports it.`,
        'If you cannot wait, restore the database backup from before the newer Immich started. You lose everything added since then.',
      ],
      link,
    };
  }
  return {
    facts,
    steps: [
      'Go back to Immich: restore the two Immich image names and your old IMMICH_VERSION, then run: docker compose up -d. You do not need to restore a backup.',
      'Check which Gallery release supports your Immich version. If one is listed, set that exact version and switch again. If not, it is still being prepared.',
    ],
    link,
  };
};

const TITLE = "Gallery can't open this database yet";
const REASSURANCE = 'Your photos and your database are fine. Gallery stopped before changing anything.';

export const renderBlockLog = (block: DatabaseBlock): string => {
  const { facts, steps, link } = explain(block);
  return [
    '',
    TITLE,
    REASSURANCE,
    '',
    ...facts,
    '',
    'What to do now:',
    ...steps.map((step, index) => `  ${index + 1}. ${step}`),
    '',
    `${link.text}: ${link.url}`,
    `For support: first unknown migration ${block.migration}`,
    '',
  ].join('\n');
};

const escapeHtml = (text: string) =>
  text.replaceAll('&', '&amp;').replaceAll('<', '&lt;').replaceAll('>', '&gt;').replaceAll('"', '&quot;');

export const renderBlockPage = (block: DatabaseBlock): string => {
  const { facts, steps, link } = explain(block);
  return `<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>${escapeHtml(TITLE)}</title>
<style>
:root { color-scheme: light dark; }
body { max-width: 40rem; margin: 10vh auto; padding: 0 1.5rem; font: 1rem/1.6 system-ui, sans-serif; }
h1 { font-size: 1.6rem; line-height: 1.25; }
li { margin-bottom: .6rem; }
small { display: block; margin-top: 2rem; overflow-wrap: anywhere; opacity: .75; }
</style>
</head>
<body>
<main>
<h1>${escapeHtml(TITLE)}</h1>
<p><strong>${escapeHtml(REASSURANCE)}</strong></p>
${facts.map((fact) => `<p>${escapeHtml(fact)}</p>`).join('\n')}
<h2>What to do now</h2>
<ol>
${steps.map((step) => `<li>${escapeHtml(step)}</li>`).join('\n')}
</ol>
<p><a href="${link.url}">${escapeHtml(link.text)}</a></p>
<small>For support: first unknown migration ${escapeHtml(block.migration)}</small>
</main>
</body>
</html>
`;
};

/** Every answer is a 503, so the health check fails and no app or monitor takes this for a working server. */
export const createBlockedServer = (block: DatabaseBlock) => {
  const page = renderBlockPage(block);
  const error = JSON.stringify({ statusCode: 503, error: 'Service Unavailable', message: TITLE });
  return createServer((request, response) => {
    const isApi = /^\/(api|\.well-known)(\/|\?|$)/.test(request.url ?? '');
    response.writeHead(503, {
      'Cache-Control': 'no-store',
      'Content-Type': isApi ? 'application/json; charset=utf-8' : 'text/html; charset=utf-8',
    });
    response.end(isApi ? error : page);
  });
};

/**
Stops the start of a server whose database is too new for it, and explains why instead. The process stays up: an exit
would only make Docker start it again, and people who never open the log would see nothing.
*/
export const blockIncompatibleDatabase = async (): Promise<boolean> => {
  const block = await checkDatabaseCompatibility();
  if (!block) {
    return false;
  }

  console.error(renderBlockLog(block));
  const { host, port, workers } = new ConfigRepository().getEnv();
  if (workers.includes(ImmichWorker.Api)) {
    createBlockedServer(block).listen(port, host);
  } else {
    // Nothing listens in a container that only runs background jobs, so a timer keeps it alive.
    setInterval(() => {}, 2 ** 30);
  }
  return true;
};
