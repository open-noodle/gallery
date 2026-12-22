import { defaults } from 'src/dtos/config.dto.js';
import { minFaceSizeOf } from 'src/gallery/utils/face-size.js';
import { suggestionMinDistance } from 'src/gallery/utils/person-fit.js';

const configWith = (minFaceSize?: number) => ({
  image: { ...defaults.image, preview: { ...defaults.image.preview, size: 1080 } },
  machineLearning: {
    ...defaults.machineLearning,
    facialRecognition: { ...defaults.machineLearning.facialRecognition, minFaceSize: minFaceSize as number },
  },
});

describe('minFaceSizeOf', () => {
  it('is off by default, and for a config saved before the setting existed', () => {
    expect(defaults.machineLearning.facialRecognition.minFaceSize).toBe(0);
    expect(minFaceSizeOf(defaults)).toBeUndefined();
    expect(minFaceSizeOf(configWith(undefined))).toBeUndefined();
  });

  it('measures on the configured preview', () => {
    expect(minFaceSizeOf(configWith(60))).toEqual({ width: 60, previewSize: 1080 });
  });
});

describe('suggestionMinDistance with minFaceSize', () => {
  it('also suggests close faces, since recognition may have left them out for their size', () => {
    expect(suggestionMinDistance(configWith(0).machineLearning)).toBe(0.5);
    expect(suggestionMinDistance(configWith(60).machineLearning)).toBeLessThan(0);
  });
});
