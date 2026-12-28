import { ForbiddenException, Injectable } from '@nestjs/common';
import { DateTime } from 'luxon';
import { AssetResponseDto } from 'src/dtos/asset-response.dto.js';
import { AuthDto } from 'src/dtos/auth.dto.js';
import { SearchSuggestionType, SmartSearchDto } from 'src/dtos/search.dto.js';
import { AssetType, AssetVisibility } from 'src/enum.js';
import { DescribePartKind, DescribeRequestDto, DescribeResponseDto } from 'src/gallery/dtos/describe.dto.js';
import { pickPhotos } from 'src/gallery/utils/describe-pick.js';
import { DescribePart, describe } from 'src/gallery/utils/describe.js';
import { BaseService } from 'src/services/base.service.js';
import { SearchService } from 'src/services/search.service.js';
import { isSmartSearchEnabled } from 'src/utils/misc.js';

/** Enough to spread a collage over years; of what is ranked by likeness, only the closest are still about it. */
const CANDIDATES = 240;
const CLOSEST = 60;
/** People and places one by one: no more requests than this. */
const MOST_REQUESTS = 6;

type Filters = Partial<
  Pick<SmartSearchDto, 'personIds' | 'city' | 'state' | 'country' | 'takenAfter' | 'takenBefore' | 'isFavorite'>
>;
type Place = Pick<Filters, 'city' | 'state' | 'country'>;

/**
`POST /search/describe`: photos for a sentence. It asks the search routes' own service for everything, so it sees exactly what
the viewer's search sees and has no scope of its own.
*/
@Injectable()
export class DescribeService extends BaseService {
  private _search?: SearchService;
  // Kept: it remembers what it asked the machine learning service.
  private get search() {
    return (this._search ??= BaseService.create(SearchService, this));
  }

  async describe(auth: AuthDto, { text, language, look, size }: DescribeRequestDto): Promise<DescribeResponseDto> {
    if (auth.sharedLink) {
      throw new ForbiddenException('Forbidden');
    }

    const suggest = async (type: SearchSuggestionType) => {
      const names = await this.search.getSearchSuggestions(auth, { type, withSharedSpaces: true });
      return names.filter((name) => name !== null);
    };
    const [{ people }, cities, states, countries, { machineLearning }] = await Promise.all([
      this.search.getFilterSuggestions(auth, { withSharedSpaces: true }),
      suggest(SearchSuggestionType.CITY),
      suggest(SearchSuggestionType.STATE),
      suggest(SearchSuggestionType.COUNTRY),
      this.getConfig({ withCache: true }),
    ]);
    const { title, parts } = describe(text, { people, cities, states, countries }, DateTime.utc(), language, look);

    const query = parts.find((part) => part.kind === 'search')?.label;
    const canSearch = isSmartSearchEnabled(machineLearning);
    const isUsed = (part: DescribePart) => part.kind !== 'unclear' && (part.kind !== 'search' || canSearch);
    const used = parts.filter((part) => isUsed(part));

    const photos = used.length > 0 ? await this.find(auth, used, canSearch ? query : undefined, language) : [];
    return {
      title,
      parts: parts.map((part) => ({
        kind: part.kind === 'unclear' ? DescribePartKind.Person : (part.kind as DescribePartKind),
        text: part.text,
        label: part.label,
        isUsed: isUsed(part),
        ...(part.kind === 'unclear' && { options: part.options }),
      })),
      assets: pickPhotos(photos, size, canSearch && query !== undefined),
    };
  }

  /** Photos that fit everything. Where there are none, those of each person and each place. */
  private async find(auth: AuthDto, parts: DescribePart[], query: string | undefined, language?: string) {
    const people = parts.filter((part) => part.kind === 'person').map(({ ids }) => ids);
    const places = parts.filter((part) => part.kind === 'place').map((part): Place => ({ [part.place]: part.label }));
    const time = parts.find((part) => part.kind === 'time');
    const rest: Filters = {
      ...(time && { takenAfter: time.after, takenBefore: time.before }),
      ...(parts.some((part) => part.kind === 'favorite') && { isFavorite: true }),
    };

    // A city and its country are one place; two cities are two.
    const combined = Object.assign({}, ...places) as Place;
    const isOnePlace = Object.keys(combined).length === places.length;
    const each = places.length > 0 ? places : [{}];
    // Of two people with the same name it can be either, together with everybody else.
    let together: string[][] = [[]];
    for (const ids of people) {
      together = together.flatMap((chosen) => ids.map((id) => [...chosen, id]));
    }
    const everyone = together.map((personIds): Filters => (personIds.length > 0 ? { personIds } : {}));
    const attempts: Filters[][] = [
      everyone.flatMap((who) => (isOnePlace ? [combined] : each).map((place) => ({ ...who, ...place }))),
      everyone.flatMap((who) => each.map((place) => ({ ...who, ...place }))),
      people.flat().flatMap((id) => each.map((place) => ({ personIds: [id], ...place }))),
    ];

    for (const attempt of attempts) {
      const found = await Promise.all(
        attempt.slice(0, MOST_REQUESTS).map((filters) => this.request(auth, { ...rest, ...filters }, query, language)),
      );
      const photos = takeTurns(found);
      if (photos.length > 0) {
        return photos;
      }
      if (people.length < 2 && places.length < 2) {
        break;
      }
    }
    return [];
  }

  private async request(auth: AuthDto, filters: Filters, query: string | undefined, language?: string) {
    const request = { ...filters, type: AssetType.Image, visibility: AssetVisibility.Timeline, withSharedSpaces: true };
    if (query === undefined) {
      return this.search.searchRandom(auth, { ...request, size: CANDIDATES });
    }
    const { assets } = await this.search.searchSmart(auth, { ...request, query, language, size: CLOSEST });
    return assets.items;
  }
}

/** The first of each, then the second of each: the best matches stay in front. Each photo once. */
const takeTurns = (lists: AssetResponseDto[][]) => {
  const all = new Map<string, AssetResponseDto>();
  for (let k = 0; k < Math.max(0, ...lists.map(({ length }) => length)); k++) {
    for (const { [k]: photo } of lists) {
      if (photo && !all.has(photo.id)) {
        all.set(photo.id, photo);
      }
    }
  }
  return all.values().toArray();
};
