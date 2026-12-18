// A missing building entry means the product isn't sold there.
export function buildingStock(product, buildingId) {
  const stock = product?.buildingStocks?.[buildingId];
  return Number.isSafeInteger(stock) && stock >= 0 ? stock : null;
}

export function stockConflict(error) {
  return ['PRODUCT_409_1', 'PRODUCT_409_2'].includes(error.errorCode);
}
