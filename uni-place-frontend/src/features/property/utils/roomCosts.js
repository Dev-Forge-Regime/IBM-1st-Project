import { formatMoney } from '../../../shared/utils/formatMoney';

export function roomCosts(room) {
  return room.rentalCosts ?? {
    currency: room.currency ?? 'KRW',
    unit: room.unit ?? 'major',
    rent: room.rentPrice,
    managementFee: room.manageFee,
    refundableDeposit: room.deposit,
  };
}

export function formatRoomCosts(room) {
  const costs = roomCosts(room);
  return {
    rent: formatMoney(costs.rent, costs.currency ?? null, '미정'),
    managementFee: formatMoney(costs.managementFee, costs.currency ?? null, '미정'),
    deposit: formatMoney(costs.refundableDeposit, costs.currency ?? null, '미정'),
  };
}
