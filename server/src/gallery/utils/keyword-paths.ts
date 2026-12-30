/** ChromaForge's hierarchical list contains the explicit keyword paths. Its
 * flat list also includes compatibility copies of every hierarchy level.
 * Keep explicit standalone paths and unrelated flat keywords; do not infer
 * equivalence for other metadata writers or an absent hierarchy. */
export function mergeKeywordPaths(
  hierarchical: string[],
  flat: string[],
  creatorTool: unknown,
): string[] {
  const isChromaForge = typeof creatorTool === 'string' && creatorTool.trim().toLowerCase() === 'chromaforge';
  const levels = new Set(
    isChromaForge ? hierarchical.flatMap((path) => path.split('/').map((level) => level.replaceAll('|', '/'))) : [],
  );
  return [...new Set([...hierarchical, ...flat.filter((keyword) => !levels.has(keyword))])];
}
