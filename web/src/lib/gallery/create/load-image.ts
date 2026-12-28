/**
A photo that is drawn on a canvas and read back from it, to change its colors or to save the result. With
`IMMICH_S3_SERVE_MODE=redirect` it comes from the bucket's own origin, and without asking for CORS the browser would show
it but refuse to give any of the canvas back.
*/
export const loadImageForCanvas = async (src: string) => {
  const image = new Image();
  image.crossOrigin = 'anonymous';
  image.src = src;
  await image.decode();
  return image;
};
