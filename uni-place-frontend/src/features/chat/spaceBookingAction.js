import { isContractDay } from '../reservation/utils/spaceContracts';
import { slotMinute } from '../reservation/utils/slotTime';

const bookingFields = ['buildingId', 'spaceId', 'date', 'srNoPeople', 'people', 'startAt', 'endAt'];

function positiveInt(value) {
  if (typeof value !== 'number' && (typeof value !== 'string' || !/^\d+$/.test(value))) return undefined;
  const number = Number(value);
  return Number.isInteger(number) && number > 0 && number <= 2147483647 ? number : undefined;
}

function bookingAction({ buildingId, spaceId, date, people, startAt, endAt }) {
  const action = {
    type: 'space_reserve',
    buildingId: positiveInt(buildingId),
    spaceId: positiveInt(spaceId),
    date: isContractDay(date) ? date : undefined,
    people: positiveInt(people),
  };
  const start = slotMinute(startAt);
  const end = slotMinute(endAt);
  if (action.buildingId && action.spaceId && start && end && start < end &&
      start.slice(0, 10) === end.slice(0, 10) && (!date || start.slice(0, 10) === date)) {
    action.startAt = start;
    action.endAt = end;
  }
  return action;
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
  if (bookingFields.some(key => params.has(key))) {
    if (bookingFields.some(key => params.getAll(key).length > 1)) return { type: 'space_reserve' };
    return bookingAction({
      buildingId: params.get('buildingId'), spaceId: params.get('spaceId'), date: params.get('date'),
      people: params.get('srNoPeople') ?? params.get('people'),
      startAt: params.get('startAt'), endAt: params.get('endAt'),
    });
  }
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
