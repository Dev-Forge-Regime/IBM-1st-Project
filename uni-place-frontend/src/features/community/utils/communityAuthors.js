function anonymous(item) {
  return String(item?.anonymity ?? '').toUpperCase() === 'Y';
}

export function boardAuthor(board, isAdmin) {
  if (!anonymous(board)) return board?.userId ?? '-';
  if (isAdmin && board.realUserId)
    return board.realUserNickname ?? board.realUserId;
  return '익명(글쓴이)';
}

export function replyAuthor(reply, isAdmin) {
  if (!anonymous(reply)) return reply.userId ?? '-';
  if (isAdmin && reply.realUserId) return reply.realUserId;
  const number = reply.anonymousNumber;
  return Number.isSafeInteger(number) && number > 0 ? `익명${number}` : '익명';
}
