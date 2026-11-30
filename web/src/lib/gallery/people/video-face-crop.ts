import type { Faces } from '#lib/managers/asset-viewer-manager.svelte.ts';
import { authManager } from '#lib/managers/auth-manager.svelte.ts';
import { createUrl } from '#lib/utils.ts';
import type { FaceBox } from '#lib/utils/people-utils.ts';

/**
The server lets the browser cache a face's images, but a refresh of a video keeps each matched face's id and moves it
to a better frame, so the face's box goes in the URL: a moved face is a new URL, an unchanged one stays cached.
*/
const versioned = (path: string, face: FaceBox) => {
  const { imageWidth, imageHeight, boundingBoxX1, boundingBoxY1, boundingBoxX2, boundingBoxY2 } = face;
  const c = [imageWidth, imageHeight, boundingBoxX1, boundingBoxY1, boundingBoxX2, boundingBoxY2].join('-');
  return createUrl(path, { ...authManager.params, c });
};

/** The server's crop of a face: of a video face sampled across the whole video, cut from its best frame. */
export const getVideoFaceCropUrl = (id: string, face: FaceBox) => versioned(`/faces/${id}/thumbnail`, face);

/** The whole frame a sampled video face's box refers to (#1363). */
export const getVideoFaceFrameUrl = (id: string, face: FaceBox) => versioned(`/faces/${id}/frame`, face);

/**
A server-rendered crop of a video face, as a data URL. A face sampled across the whole video is cut from its best
frame at full resolution (specs/2026-10-31-video-face-frames-design.md); cropping in the browser could only cut the
box out of the video's poster thumbnail, which may show a different moment. Null when the server cannot serve it
(an older server without the route, or no access), so the caller falls back to cropping the thumbnail.
*/
export const fetchVideoFaceCrop = async (face: Faces): Promise<string | null> => {
  try {
    const response = await fetch(getVideoFaceCropUrl(face.id, face));
    if (!response.ok) {
      return null;
    }

    const blob = await response.blob();
    return await new Promise<string | null>((resolve) => {
      const reader = new FileReader();
      reader.addEventListener('load', () => resolve(typeof reader.result === 'string' ? reader.result : null));
      reader.addEventListener('error', () => resolve(null));
      reader.readAsDataURL(blob);
    });
  } catch {
    return null;
  }
};
