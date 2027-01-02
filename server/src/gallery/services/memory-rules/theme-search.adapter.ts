import { SystemConfig } from 'src/dtos/config.dto.js';
import { AssetType, AssetVisibility } from 'src/enum.js';
import { ThemeSearchAsset, ThemeSearchPort } from 'src/gallery/services/memory-rules/theme-search.port.js';
import { PROCESSING } from 'src/gallery/utils/asset-private.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { MachineLearningRepository } from 'src/repositories/machine-learning.repository.js';
import { SearchRepository } from 'src/repositories/search.repository.js';
import { isSmartSearchEnabled } from 'src/utils/misc.js';

/**
`searchSmart` now filters `takenAfter`/`takenBefore` on `localDateTime` (src/utils/asset-filter.ts),
the column every memory rule buckets by, so this margin is no longer needed to catch skewed
assets. It is kept because removing it changes which top-N results a themed memory sees; the
calling rule still filters the results to the exact year by `localDateTime`.
*/
export const SEARCH_WINDOW_MARGIN_DAYS = 2;
const SEARCH_WINDOW_MARGIN_MS = SEARCH_WINDOW_MARGIN_DAYS * 24 * 60 * 60 * 1000;

/** `ThemeSearchPort` backed by real CLIP text encoding + smart search. Memoizes embeddings. */
export class MemoryThemeSearchAdapter implements ThemeSearchPort {
  private readonly cache = new Map<string, string>();

  constructor(
    private machineLearningRepository: Pick<MachineLearningRepository, 'encodeText'>,
    private searchRepository: Pick<SearchRepository, 'searchSmart'>,
    private getConfig: () => Promise<SystemConfig>,
    private logger: Pick<LoggingRepository, 'warn'>,
  ) {}

  async resolveEmbedding(themeKey: string, query: string): Promise<string | null> {
    const config = await this.getConfig();
    if (!isSmartSearchEnabled(config.machineLearning)) {
      return null;
    }

    const { modelName } = config.machineLearning.clip;
    // No caller passes a language in this batch (model default). Still included in the cache
    // key so a future non-English deployment cannot serve a stale English embedding.
    const language: string | undefined = undefined;
    const cacheKey = `${modelName}:${language ?? 'default'}:${themeKey}`;

    const cached = this.cache.get(cacheKey);
    if (cached !== undefined) {
      return cached;
    }

    try {
      const embedding = await this.machineLearningRepository.encodeText(query, { modelName, language });
      this.cache.set(cacheKey, embedding);
      return embedding;
    } catch (error) {
      this.logger.warn(
        `Failed to resolve theme embedding for "${themeKey}": ${error instanceof Error ? error.message : error}`,
      );
      return null;
    }
  }

  async searchByEmbedding({
    ownerId,
    embedding,
    takenAfter,
    takenBefore,
    size,
  }: {
    ownerId: string;
    embedding: string;
    takenAfter: Date;
    takenBefore: Date;
    size: number;
  }): Promise<ThemeSearchAsset[]> {
    const config = await this.getConfig();
    const widenedAfter = new Date(takenAfter.getTime() - SEARCH_WINDOW_MARGIN_MS);
    const widenedBefore = new Date(takenBefore.getTime() + SEARCH_WINDOW_MARGIN_MS);

    const { items } = await this.searchRepository.searchSmart(
      { page: 1, size },
      {
        embedding,
        userIds: [ownerId],
        takenAfter: widenedAfter,
        takenBefore: widenedBefore,
        type: AssetType.Image,
        visibility: AssetVisibility.Timeline,
        maxDistance: config.memories.themeMaxDistance,
        // Building memories is processing: the owner's private photos take part, and are hidden when shown.
        privateViewer: PROCESSING,
      },
    );

    return items.map(({ id, localDateTime }) => ({ id, localDateTime }));
  }
}
