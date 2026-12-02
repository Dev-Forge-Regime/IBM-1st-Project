import { formatMoney } from '../../../shared/utils/formatMoney';

export function formatRoomCosts(room) {
  const costs = room.rentalCosts ?? {
    currency: 'KRW',
    rent: room.rentPrice,
    managementFee: room.manageFee,
    refundableDeposit: room.deposit,
  };
  return {
    rent: formatMoney(costs.rent, costs.currency ?? null, '미정'),
    managementFee: formatMoney(costs.managementFee, costs.currency ?? null, '미정'),
    deposit: formatMoney(costs.refundableDeposit, costs.currency ?? null, '미정'),
  };
}
