import { useEffect, useRef, useState } from 'react';
import { api } from '../../../../app/http/axiosInstance';
import { newRequestId } from '../../../../shared/utils/requestId';
import { downloadDocument } from '../../../chat/api/downloadDocument';
import { orderFormRegenerationMessage, orderFormUnavailableMessage, requestOrderForm } from '../../../chat/api/orderFormApi';
import { propertyApi } from '../../../property/api/propertyApi';
import styles from './AdminRoomServiceHub.module.css';

const numberFormat = new Intl.NumberFormat('ko-KR');
const maxWorkbookInteger = 999_999_999_999_999n;

function parseQuantity(value) {
  if (!/^\d{1,15}$/.test(value)) return null;
  return Number(value) || null;
}

function estimateOrder(review) {
  const items = [];
  let supply = 0n;
  let tax = 0n;
  for (const { included, prod_nm, order_qty, unit_price } of review ?? []) {
    if (!included) continue;
    const quantity = parseQuantity(order_qty);
    if (quantity === null) return { issue: '발주 수량을 1 이상의 정수로 입력해 주세요.' };
    if (!Number.isSafeInteger(unit_price) || unit_price < 0) {
      return { issue: '단가를 확인할 수 없는 품목을 제외하고 다시 시도해 주세요.' };
    }
    const lineSupply = BigInt(quantity) * BigInt(unit_price);
    supply += lineSupply;
    tax += lineSupply / 10n;
    items.push({ prod_nm, order_qty: quantity, unit_price });
  }
  if (!items.length) return { issue: '발주할 품목을 한 개 이상 선택해 주세요.' };
  // Excel preserves up to 15 significant decimal digits in a numeric cell.
  if (supply + tax > maxWorkbookInteger) return { issue: '발주금액이 엑셀의 15자리 한도를 넘습니다. 수량을 줄여 주세요.' };
  return { items, supply, tax };
}

export default function AdminOrderForm({ adminId }) {
  const storageKey = `roomservice-order-forms:${adminId}`;
  const [forms, setForms] = useState(() => {
    try {
      return JSON.parse(sessionStorage.getItem(storageKey)) ?? {};
    } catch {
      return {};
    }
  });
  const [buildings, setBuildings] = useState([]);
  const [buildingId, setBuildingId] = useState('');
  const [review, setReview] = useState(null);
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState('');
  const task = useRef(null);
  const saved = forms[buildingId];
  const estimate = review ? estimateOrder(review) : null;

  useEffect(() => {
    let active = true;
    async function loadBuildings() {
      const list = [];
      try {
        for (let page = 1; active; page += 1) {
          const result = await propertyApi.getBuildings({ page, size: 100 });
          const content = result?.content ?? result;
          if (Array.isArray(content)) list.push(...content);
          if (page >= (result?.totalPages ?? 1)) break;
        }
        if (active) setBuildings(list);
      } catch {
        if (active) setNotice('빌딩 목록을 불러올 수 없습니다. 페이지를 새로고침해 주세요.');
      }
    }
    loadBuildings();
    return () => {
      active = false;
      task.current?.abort();
    };
  }, []);

  function saveForm(form) {
    const next = { ...forms };
    if (form) next[buildingId] = form;
    else delete next[buildingId];
    setForms(next);
    try {
      sessionStorage.setItem(storageKey, JSON.stringify(next));
    } catch {
      // Keep the request available in this view when storage is unavailable.
    }
  }

  async function run(action, fallback = () => '요청을 처리할 수 없습니다. 다시 시도해 주세요.') {
    if (task.current) return;
    const controller = new AbortController();
    task.current = controller;
    setBusy(true);
    setNotice('');
    try {
      await action(controller.signal);
    } catch (error) {
      if (!controller.signal.aborted) setNotice(fallback(error));
    } finally {
      task.current = null;
      if (!controller.signal.aborted) setBusy(false);
    }
  }

  function reviewItems() {
    run(async (signal) => {
      setReview(null);
      const { data } = await api.post('/ai/payment/order-suggestion', {
        intent: 'PAYMENT_ORDER_SUGGESTION',
        buildingId: Number(buildingId),
      }, { signal });
      if (signal.aborted) return;
      const suggestions = (data?.data ?? data)?.metadata?.suggestions;
      if (!Array.isArray(suggestions)) {
        throw new Error('Missing order suggestions');
      }
      if (!suggestions.length) {
        setNotice('발주를 추천할 품목이 없습니다.');
        return;
      }
      setReview(suggestions.map((item) => ({
        ...item,
        included: true,
        order_qty: String(item.order_qty ?? ''),
      })));
    }, () => '발주 품목을 불러올 수 없습니다. 다시 시도해 주세요.');
  }

  function updateItem(index, change) {
    setReview((items) => items.map((item, row) => row === index ? { ...item, ...change } : item));
  }

  async function download(fileName, signal) {
    try {
      await downloadDocument(`/ai/payment/order-form/download/${encodeURIComponent(fileName)}`, signal);
      if (!signal.aborted) setNotice('발주서 다운로드를 시작했습니다.');
    } catch (error) {
      if (signal.aborted) return;
      const regeneration = orderFormRegenerationMessage(error);
      const status = error?.response?.status;
      if (regeneration) saveForm(null);
      setNotice(regeneration || (status === 404 || status === 503
        ? orderFormUnavailableMessage
        : '발주서를 다운로드할 수 없습니다. 다시 시도해 주세요.'));
    }
  }

  function generate() {
    if (!saved?.payload && !estimate?.items) return;
    run(async (signal) => {
      const payload = saved?.payload ?? {
        intent: 'PAYMENT_ORDER_FORM_CREATE',
        requestId: newRequestId(),
        buildingId: Number(buildingId),
        approved: true,
        approvedItems: estimate.items,
      };
      setReview(null);
      saveForm({ payload });
      const result = await requestOrderForm(payload, { recoverFirst: Boolean(saved?.payload), signal });
      if (signal.aborted) return;
      const fileName = result.metadata?.file_name;
      if (!fileName) {
        setNotice('발주서 파일을 생성할 수 없습니다. 다시 시도해 주세요.');
        return;
      }
      saveForm({ fileName });
      await download(fileName, signal);
    }, (error) => {
      if (error?.response?.data?.errorCode === 'AI_ORDER_REQUEST_INVALID') {
        saveForm(saved?.fileName ? saved : null);
        return '품목 수, 수량과 금액을 확인해 주세요. 품목을 다시 검토할 수 있습니다.';
      }
      if (error?.response?.data?.errorCode === 'FILE_AI_503') {
        return '발주서 생성 서비스를 사용할 수 없습니다. 잠시 후 같은 요청으로 다시 시도해 주세요.';
      }
      const regeneration = orderFormRegenerationMessage(error);
      if (regeneration) saveForm(null);
      return regeneration || '발주서 생성을 확인할 수 없습니다. 같은 요청으로 다시 시도해 주세요.';
    });
  }

  return (
    <section className={styles.orderSection} aria-labelledby="roomservice-order-heading" aria-busy={busy}>
      <h2 id="roomservice-order-heading">발주서</h2>
      <div className={styles.orderActions}>
        <label>
          발주 건물
          <select
            className={styles.buildingSelect}
            disabled={busy}
            value={buildingId}
            onChange={(event) => {
              setBuildingId(event.target.value);
              setReview(null);
              setNotice('');
            }}
          >
            <option value="">빌딩 선택</option>
            {buildings.map((building) => (
              <option key={building.buildingId} value={building.buildingId}>{building.buildingNm}</option>
            ))}
          </select>
        </label>
        {saved?.fileName && (
          <button type="button" className={styles.orderFormBtn} disabled={busy}
            onClick={() => run((signal) => download(saved.fileName, signal))}>
            기존 발주서 다운로드
          </button>
        )}
        {saved?.payload ? (
          <button type="button" className={styles.orderFormBtn} disabled={busy} onClick={generate}>
            발주서 생성 다시 시도
          </button>
        ) : (
          <button type="button" className={styles.orderFormBtn} disabled={busy || !buildingId} onClick={reviewItems}>
            {saved?.fileName ? '새 발주 품목 검토' : '발주 품목 검토'}
          </button>
        )}
      </div>
      {review && (
        <div className={styles.orderReview}>
          <div className={styles.orderTable}>
            <table aria-label="추천 발주 품목">
              <thead>
                <tr>
                  <th scope="col">품목</th><th scope="col">현재 재고</th><th scope="col">발주 수량</th>
                  <th scope="col">단가</th><th scope="col">포함</th>
                </tr>
              </thead>
              <tbody>
                {review.map((item, index) => (
                  <tr key={index}>
                    <th scope="row">{item.prod_nm}</th>
                    <td>{numberFormat.format(item.prod_stock)}</td>
                    <td>
                      <input
                        className={styles.orderQuantity}
                        aria-label={`${item.prod_nm} 발주 수량`}
                        aria-invalid={item.included && parseQuantity(item.order_qty) === null}
                        type="text"
                        inputMode="numeric"
                        value={item.order_qty}
                        disabled={busy || !item.included}
                        onChange={(event) => updateItem(index, { order_qty: event.target.value })}
                      />
                    </td>
                    <td>{Number.isSafeInteger(item.unit_price) ? `${numberFormat.format(item.unit_price)}원` : '—'}</td>
                    <td>
                      <input
                        aria-label={`${item.prod_nm} 발주 포함`}
                        type="checkbox"
                        checked={item.included}
                        disabled={busy}
                        onChange={(event) => updateItem(index, { included: event.target.checked })}
                      />
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          {estimate.issue ? (
            <p className={styles.orderIssue} aria-live="polite">{estimate.issue}</p>
          ) : (
            <dl className={styles.orderAmounts} aria-label="예상 발주금액">
              <div><dt>공급가액</dt><dd>{numberFormat.format(estimate.supply)}원</dd></div>
              <div><dt>세액</dt><dd>{numberFormat.format(estimate.tax)}원</dd></div>
              <div><dt>발주금액</dt><dd>{numberFormat.format(estimate.supply + estimate.tax)}원</dd></div>
            </dl>
          )}
          <div className={styles.orderActions}>
            <button type="button" className={styles.orderFormBtn} disabled={busy || Boolean(estimate.issue)} onClick={generate}>
              확인하고 발주서 생성 및 다운로드
            </button>
            <button type="button" className={styles.cancelReview} disabled={busy} onClick={() => setReview(null)}>
              검토 취소
            </button>
          </div>
        </div>
      )}
      <p role="status" className={styles.orderNotice}>{busy ? '처리 중…' : notice}</p>
    </section>
  );
}
