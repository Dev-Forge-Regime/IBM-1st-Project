import { expect, it } from 'vitest';
import { spaceButtonAction } from './spaceBookingAction';

const message = {
  content: 'building_id: 1 space_id: 9',
  metadata: { recommend_type: 'space_reserve', building_id: 2, space_id: 4,
    date: '2027-01-05', start_at: '2027-01-05T08:00', end_at: '2027-01-05T10:00', sr_no_people: 3 },
};

it('keeps a partial booking link independent of both text and structured recommendations', () => {
  const action = spaceButtonAction(new URLSearchParams('buildingId=5&date=2027-01-08'), message);
  expect(action).toMatchObject({ buildingId: 5, date: '2027-01-08' });
  expect(action.spaceId).toBeUndefined();
  expect(action.startAt).toBeUndefined();
  expect(action.people).toBeUndefined();
});

it('only uses legacy IDs when the reply has exactly one pair', () => {
  const open = content => spaceButtonAction(new URLSearchParams(), { content });
  expect(open(message.content)).toMatchObject({ buildingId: 1, spaceId: 9 });
  expect(open(message.content + ', space_id: 10')).toEqual({ type: 'space_reserve' });
  expect(open('building_id: 1')).toEqual({ type: 'space_reserve' });
});

it('requires unambiguous IDs and a complete range on the same Seoul day before selecting a time', () => {
  for (const query of [
    'buildingId=1&spaceId=2&spaceId=3', 'buildingId=1&spaceId=-3',
    'buildingId=2147483648&spaceId=3', 'spaceId=3', 'buildingId=1&spaceId=3&date=2027-01-06',
  ]) {
    const params = new URLSearchParams(query + '&startAt=2027-01-04T23:00Z&endAt=2027-01-05T01:00Z');
    const action = spaceButtonAction(params, message);
    expect(action.startAt).toBeUndefined();
    expect(action.endAt).toBeUndefined();
  }
});
