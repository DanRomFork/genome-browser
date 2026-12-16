/** The annotation set shown by a JBrowse track, from the track id `annotations-<set-id>` (DataLayout.trackId). */
export function annotationSetOfTrack(trackId: string, sets: { id: string }[]): string | undefined {
  return sets.find((set) => trackId === `annotations-${set.id}`)?.id
}
