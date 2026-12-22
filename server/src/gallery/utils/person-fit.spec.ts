import { defaults } from 'src/dtos/config.dto.js';
import { findFittingPerson, suggestionMinDistance } from 'src/gallery/utils/person-fit.js';

const configWith = (maxPersonDistance: number) => ({
  ...defaults.machineLearning,
  facialRecognition: {
    ...defaults.machineLearning.facialRecognition,
    maxDistance: 0.5,
    minFaces: 3,
    maxPersonDistance,
  },
});

const match = (id: string, personGroupId: string | null) => ({ id, personGroupId, distance: 0.3 });

const search = { clusterGroupId: 'cluster', embedding: '[1]', maxDistance: 0.5 };

const newRepositories = (nearPeople: string[], neighbours: ReturnType<typeof match>[] = []) => ({
  identity: {
    isFaceNearPerson: vi.fn((_: string, person: string) => Promise.resolve(nearPeople.includes(person))),
  },
  search: { searchFaces: vi.fn(() => Promise.resolve(neighbours)) },
});

describe('findFittingPerson', () => {
  it('is off by default and then asks the database nothing', async () => {
    expect(defaults.machineLearning.facialRecognition.maxPersonDistance).toBe(0);
    const { identity, search: faces } = newRepositories([]);

    await expect(
      findFittingPerson(identity, faces, configWith(0), { faceId: 'face', personGroupId: 'anna', search }),
    ).resolves.toEqual({ personGroupId: 'anna', mayStartPerson: true });
    expect(identity.isFaceNearPerson).not.toHaveBeenCalled();
    expect(faces.searchFaces).not.toHaveBeenCalled();
  });

  it('changes nothing for a face that matched no person', async () => {
    const { identity, search: faces } = newRepositories([]);

    await expect(
      findFittingPerson(identity, faces, configWith(0.6), { faceId: 'face', personGroupId: null, search }),
    ).resolves.toEqual({ personGroupId: undefined, mayStartPerson: true });
    expect(identity.isFaceNearPerson).not.toHaveBeenCalled();
    expect(faces.searchFaces).not.toHaveBeenCalled();
  });

  it('does not search again when the person fits', async () => {
    const { identity, search: faces } = newRepositories(['anna']);

    await expect(
      findFittingPerson(identity, faces, configWith(0.6), { faceId: 'face', personGroupId: 'anna', search }),
    ).resolves.toEqual({ personGroupId: 'anna', mayStartPerson: true });
    expect(faces.searchFaces).not.toHaveBeenCalled();
  });

  it('searches wider for another person when the first does not fit, asking about each once', async () => {
    const { identity, search: faces } = newRepositories(
      ['ben'],
      [match('face', null), match('a1', 'anna'), match('a2', 'anna'), match('c', 'carl'), match('b', 'ben')],
    );

    await expect(
      findFittingPerson(identity, faces, configWith(0.6), { faceId: 'face', personGroupId: 'anna', search }),
    ).resolves.toEqual({ personGroupId: 'ben', mayStartPerson: true });
    expect(faces.searchFaces).toHaveBeenCalledExactlyOnceWith({ ...search, numResults: 100 });
    expect(identity.isFaceNearPerson.mock.calls).toEqual([
      ['face', 'anna', 0.6],
      ['face', 'carl', 0.6],
      ['face', 'ben', 0.6],
    ]);
  });

  it.each([
    { unassigned: 2, mayStartPerson: false },
    { unassigned: 3, mayStartPerson: true },
  ])(
    'counts only faces without a person towards a new one ($unassigned of 3)',
    async ({ unassigned, mayStartPerson }) => {
      const { identity, search: faces } = newRepositories(
        [],
        [match('a', 'anna'), ...Array.from({ length: unassigned }, (_, index) => match(`u${index}`, null))],
      );

      await expect(
        findFittingPerson(identity, faces, configWith(0.6), { faceId: 'u0', personGroupId: 'anna', search }),
      ).resolves.toEqual({ mayStartPerson });
    },
  );
});

describe('suggestionMinDistance', () => {
  it('starts above the recognition distance, or at zero when recognition can turn a close face down', () => {
    expect(suggestionMinDistance(configWith(0))).toBe(0.5);
    expect(suggestionMinDistance(configWith(0.6))).toBeLessThan(0);
  });
});
