import type { AssetFaceResponseDto, PersonResponseDto } from '@immich/sdk';

type Faces = { data: unknown[]; people: unknown[]; facesByPersonId: Map<string, unknown[]> };

/** The viewer's `assetFaces`, from the people of an asset, their faces, and every face (the rest belong to nobody). */
export const assetFacesOf = ({ data, people, facesByPersonId }: Faces): AssetFaceResponseDto[] => {
  const persons = new Map((people as PersonResponseDto[]).map((person) => [person.id, person]));
  for (const id of facesByPersonId.keys()) {
    if (!persons.has(id)) {
      persons.set(id, { id, name: '' } as PersonResponseDto);
    }
  }

  const faces = [...persons].flatMap(([id, person]) =>
    ((facesByPersonId.get(id) ?? [{ id: `face-of-${id}` }]) as AssetFaceResponseDto[]).map((face) => ({
      ...face,
      person,
    })),
  );
  const known = new Set(faces.map(({ id }) => id));
  const unassigned = (data as AssetFaceResponseDto[]).filter(({ id }) => !known.has(id));
  return [...faces, ...unassigned.map((face) => ({ ...face, person: null }))];
};
