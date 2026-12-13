/**
Records the name a staged "create person" in the owner's face panel will get (#1367).
Without a name the entry is cleared, so re-staging a face with the header's "+" creates an
unnamed person, as upstream does.
*/
export const stageNewPersonName = (names: Record<string, string>, faceId: string, name?: string) => {
  const trimmed = name?.trim();
  if (trimmed) {
    names[faceId] = trimmed;
  } else {
    delete names[faceId];
  }
};
