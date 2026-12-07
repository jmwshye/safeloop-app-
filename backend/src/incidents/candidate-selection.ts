export const candidateLocationMaxAgeMs = 45_000;
const maxIncidentLocationAgeMs = 30_000;
const maxAccuracyMeters = 80;

type Position = {
  latitude: number;
  longitude: number;
  accuracyMeters: number;
  capturedAt?: string;
};

function usable(
  position: Position | null,
  at: Date,
  maxAgeMs: number,
): position is Position {
  if (!position?.capturedAt || position.accuracyMeters > maxAccuracyMeters)
    return false;
  const age = at.valueOf() - Date.parse(position.capturedAt);
  return age >= 0 && age <= maxAgeMs;
}

/** Candidates are already filtered to available workers in the incident's work building. */
export function closestCandidate<T extends { location: Position | null }>(
  origin: Position | null,
  incidentAt: Date,
  candidates: T[],
  now: Date,
): T | undefined {
  if (!usable(origin, incidentAt, maxIncidentLocationAgeMs)) return undefined;
  const rad = Math.PI / 180;
  const originLat = origin.latitude * rad;
  let closest: T | undefined;
  let minimum = Infinity;
  for (const candidate of candidates) {
    const fix = candidate.location;
    if (!usable(fix, now, candidateLocationMaxAgeMs)) continue;
    // The haversine term itself sorts in the same order as great-circle distance.
    const latitude = fix.latitude * rad;
    const longitudeDelta = (fix.longitude - origin.longitude) * rad;
    const distance =
      Math.sin((latitude - originLat) / 2) ** 2 +
      Math.cos(originLat) *
        Math.cos(latitude) *
        Math.sin(longitudeDelta / 2) ** 2;
    if (distance >= minimum) continue;
    minimum = distance;
    closest = candidate;
  }
  return closest;
}
