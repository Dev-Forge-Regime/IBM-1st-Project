import { readSpaceBookingLink, spaceBookingPrefill } from '../reservation/utils/spaceBookingLink';

function bookingAction(fields) {
  return { type: 'space_reserve', ...spaceBookingPrefill(fields) };
}

export function spaceRecommendation(metadata) {
  if (metadata?.recommend_type !== 'space_reserve') return null;
  return bookingAction({
    buildingId: metadata.building_id, spaceId: metadata.space_id, date: metadata.date,
    people: metadata.sr_no_people ?? metadata.srNoPeople ?? metadata.people,
    startAt: metadata.start_at, endAt: metadata.end_at,
  });
}

export function spaceButtonAction(params, message) {
  // A partial link must never pick up fields from another recommendation.
  const link = readSpaceBookingLink(params);
  if (link) return { type: 'space_reserve', ...link };
  const recommendation = spaceRecommendation(message?.metadata);
  if (recommendation) return recommendation;

  // Older replies included a single ID pair in the text of the same message.
  const text = typeof message?.content === 'string' ? message.content : '';
  const buildings = [...text.matchAll(/\bbuilding_id[:\s]+(\d+)\b/gi)];
  const spaces = [...text.matchAll(/\bspace_id[:\s]+(\d+)\b/gi)];
  if (buildings.length === 1 && spaces.length === 1) {
    return bookingAction({ buildingId: buildings[0][1], spaceId: spaces[0][1] });
  }
  return { type: 'space_reserve' };
}
