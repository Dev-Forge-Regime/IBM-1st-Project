import { readTourBookingLink, tourBookingPrefill } from '../reservation/utils/bookingLink';

// Older replies sometimes put the only date and time range in the answer.
function legacyTime(text, date) {
  const dates = text.match(/\b20\d{2}-\d{2}-\d{2}\b/g) ?? [];
  if (dates.length > 1 || (date && dates.length && dates[0] !== date)) return { date };
  const day = date ?? dates[0];
  if (!day) return {};
  const ranges = [...text.matchAll(/\b([01]?\d|2[0-3]):([0-5]\d)\s*[~-]\s*([01]?\d|2[0-3]):([0-5]\d)\b/g)];
  if (ranges.length !== 1) return { date: day };
  const [, fromHour, fromMinute, toHour, toMinute] = ranges[0];
  return {
    date: day,
    startAt: day + 'T' + fromHour.padStart(2, '0') + ':' + fromMinute,
    endAt: day + 'T' + toHour.padStart(2, '0') + ':' + toMinute,
  };
}

export function tourRecommendation(message) {
  const metadata = message?.metadata;
  if (metadata?.recommend_type !== 'tour_reserve') return {};
  const room = { buildingId: metadata.building_id, roomId: metadata.room_id };
  const { date, start_at: startAt, end_at: endAt } = metadata;
  if (metadata.tour_prefill_verified === true) {
    if (!room.buildingId || !room.roomId) return {};
    if (!date || !startAt || !endAt) return tourBookingPrefill(room);
  } else if (startAt == null && endAt == null && typeof message.content === 'string') {
    return tourBookingPrefill({ ...room, ...legacyTime(message.content, date) });
  }
  return tourBookingPrefill({ ...room, date, startAt, endAt });
}

export function tourButtonUrl(params, message) {
  // A verified room may deliberately have no slot. Never fill gaps from another source.
  const link = message?.metadata?.tour_prefill_verified === true ? null : readTourBookingLink(params);
  const fields = link ?? tourRecommendation(message);
  const query = new URLSearchParams();
  for (const [key, value] of Object.entries(fields)) {
    if (value != null) query.set(key, value);
  }
  return '/reservations/tour/create' + (query.size ? '?' + query : '');
}
