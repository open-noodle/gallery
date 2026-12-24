import { AssetAspectClass, AssetTypeEnum, type SearchOptionsResponseDto } from '@immich/sdk';
import { describe, expect, it } from 'vitest';
import { isSimilarPhotosSearch, searchOptionsToSuggestions, similarPhotosFilterTerms } from './similar-photos';

const queryAssetId = 'asset-1';
const terms = (search: string) => similarPhotosFilterTerms(new URL(`http://localhost/search?query={}&${search}`));

describe('similar photos', () => {
  it('is a search for a source photo alone', () => {
    expect(isSimilarPhotosSearch({ queryAssetId })).toBe(true);
    expect(isSimilarPhotosSearch({ queryAssetId, withSharedSpaces: false })).toBe(true);
    expect(isSimilarPhotosSearch({ queryAssetId, city: 'Kyoto' })).toBe(false);
    expect(isSimilarPhotosSearch({ query: 'beach' })).toBe(false);
    expect(isSimilarPhotosSearch({})).toBe(false);
  });

  it('reads the filters from the URL parameters every page uses', () => {
    expect(terms('')).toEqual({});
    expect(terms('people=person:a&type=image&aspect=portrait&year=2024')).toEqual({
      personIds: ['person:a'],
      type: AssetTypeEnum.Image,
      aspectClasses: [AssetAspectClass.Portrait],
      takenAfter: '2024-01-01T00:00:00.000Z',
      takenBefore: '2025-01-01T00:00:00.000Z',
    });
    expect(terms('description=lake&filename=IMG&ocr=menu')).toEqual({
      description: 'lake',
      originalFileName: 'IMG',
      ocr: 'menu',
    });
  });

  it('ignores an album, which the options request refuses next to shared spaces', () => {
    expect(terms('albumId=album-1&rating=4')).toEqual({ rating: 4 });
    // The options request, which counts the results, does not take this one.
    expect(terms('unidentified=true&rating=4')).toEqual({ rating: 4 });
  });

  it('maps the search options to panel suggestions, people by their filter id', () => {
    const options: SearchOptionsResponseDto = {
      availability: {
        hasAssets: true,
        hasPeople: true,
        hasTags: true,
        hasPlaces: true,
        hasCameras: true,
        hasRatings: true,
        hasImages: true,
        hasVideos: false,
        hasFavorites: true,
        hasAssetsInAlbum: true,
        hasAssetsNotInAlbum: false,
      },
      people: [{ id: 'person:a', filterId: 'person:a', name: 'Ada', count: 2, isSelected: false }],
      hasUnnamedPeople: true,
      tags: [{ id: 'tag-1', value: 'holiday', count: 1, isSelected: false }],
      countries: [{ country: 'Japan', count: 1, cities: [] }],
      cameraMakes: [{ make: 'Canon', count: 1, models: [] }],
      ratings: [{ rating: 5, count: 1 }],
      mediaTypes: [{ type: AssetTypeEnum.Image, count: 2 }],
      aspectClasses: [{ aspectClass: AssetAspectClass.Square, count: 1 }],
    };
    expect(searchOptionsToSuggestions(options)).toEqual({
      countries: ['Japan'],
      cameraMakes: ['Canon'],
      tags: [{ id: 'tag-1', name: 'holiday' }],
      people: [{ id: 'person:a', name: 'Ada', thumbnailUrl: expect.stringContaining('/people/a/thumbnail') }],
      ratings: [5],
      mediaTypes: ['IMAGE'],
      hasUnnamedPeople: true,
      hasFavorites: true,
      hasAssetsInAlbum: true,
      hasAssetsNotInAlbum: false,
      aspectClasses: ['square'],
    });
  });
});
