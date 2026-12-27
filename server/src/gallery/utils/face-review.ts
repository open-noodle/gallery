// The order of the face review queue (specs/2026-12-26-face-review-queue-design.md).

export type FaceReviewKind = 'group' | 'face';

export interface FaceReviewCandidate {
  id: string;
  kind: FaceReviewKind;
  /** Photos one answer sorts. */
  photoCount: number;
  /** Distance to the closest named person, or null when nobody is close enough to suggest. */
  distance: number | null;
}

/**
How likely the suggested person is right, by distance. Read off labelled synthetic faces (see the design doc): about
nine in ten at 0.4, about two in ten at 0.7. It only orders the queue and is never shown to anyone.
*/
export const matchLikelihood = (distance: number) => Math.min(0.9, Math.max(0.2, 0.9 - ((distance - 0.4) * 0.7) / 0.3));

/** A group nobody resembles is mostly a stranger, so its photos count for a tenth. */
export const NO_MATCH_LIKELIHOOD = 0.1;

/** The photos an answer is expected to sort. */
export const expectedPhotos = ({ photoCount, distance }: FaceReviewCandidate) =>
  photoCount * (distance === null ? NO_MATCH_LIKELIHOOD : matchLikelihood(distance));

/** Most expected photos first. The remaining keys make the order total, so paging never repeats or drops a question. */
export const sortFaceReview = <T extends FaceReviewCandidate>(candidates: T[]): T[] =>
  candidates.toSorted(
    (a, b) =>
      expectedPhotos(b) - expectedPhotos(a) ||
      b.photoCount - a.photoCount ||
      (a.distance ?? Infinity) - (b.distance ?? Infinity) ||
      a.id.localeCompare(b.id),
  );
