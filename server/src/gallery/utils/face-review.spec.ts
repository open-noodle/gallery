import {
  expectedPhotos,
  matchLikelihood,
  sortFaceReview,
  type FaceReviewCandidate,
} from 'src/gallery/utils/face-review.js';

const candidate = (id: string, photoCount: number, distance: number | null): FaceReviewCandidate => ({
  id,
  kind: photoCount === 1 ? 'face' : 'group',
  photoCount,
  distance,
});

describe('face review order', () => {
  it.each([
    [0.1, 0.9],
    [0.4, 0.9],
    [0.55, 0.55],
    [0.7, 0.2],
    [1.2, 0.2],
  ])('takes a match at distance %s for right with likelihood %s', (distance, likelihood) => {
    expect(matchLikelihood(distance)).toBeCloseTo(likelihood);
  });

  it('counts a tenth of the photos of a group that resembles nobody', () => {
    expect(expectedPhotos(candidate('a', 50, null))).toBeCloseTo(5);
  });

  it('puts the answer that is expected to sort the most photos first', () => {
    const near = candidate('near', 10, 0.3);
    const far = candidate('far', 20, 0.7);
    const stranger = candidate('stranger', 30, null);
    const face = candidate('face', 1, 0.55);

    expect(sortFaceReview([face, stranger, far, near]).map(({ id }) => id)).toEqual([
      'near',
      'far',
      'stranger',
      'face',
    ]);
  });

  it('breaks ties by photos, then distance, then id, whatever the input order', () => {
    const a = candidate('a', 5, null);
    const b = candidate('b', 5, null);
    const close = candidate('c', 5, 0.1);
    const closer = candidate('d', 5, 0.05);

    const expected = ['d', 'c', 'a', 'b'];
    expect(sortFaceReview([b, close, a, closer]).map(({ id }) => id)).toEqual(expected);
    expect(sortFaceReview([closer, a, close, b]).map(({ id }) => id)).toEqual(expected);
  });
});
