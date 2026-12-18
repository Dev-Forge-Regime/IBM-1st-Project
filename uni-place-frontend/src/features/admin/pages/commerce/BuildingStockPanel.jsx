import React, { useEffect, useRef, useState } from 'react';
import { adminApi } from '../../api/adminApi';
import styles from './AdminProductList.module.css';

const MAX_STOCK = 2147483647;
const validStock = (value) =>
  Number.isInteger(value) && value >= 0 && value <= MAX_STOCK;

async function loadBuildings(active) {
  const buildings = new Map();
  for (let page = 1; active(); page += 1) {
    const data = await adminApi.getBuildings({
      page,
      size: 100,
      sort: 'buildingId',
      direct: 'ASC',
    });
    const content = data?.content ?? data;
    if (!Array.isArray(content))
      throw new Error('건물 목록을 확인할 수 없습니다.');
    for (const building of content) {
      buildings.set(building.buildingId, building);
    }
    if (page >= (data.totalPages ?? 1)) break;
  }
  return Array.from(buildings.values());
}

async function loadStocks(prodId) {
  const rows = await adminApi.getProductBuildingStocks(prodId);
  if (!Array.isArray(rows) || rows.some((row) => !validStock(row.stock))) {
    throw new Error('재고 정보를 확인할 수 없습니다.');
  }
  return new Map(rows.map((row) => [row.buildingId, row.stock]));
}

function StockRow({ prodId, building, initialStock, onStockChange }) {
  const { buildingId } = building;
  const buildingNm = building.buildingNm ?? `건물 #${buildingId}`;
  const [current, setCurrent] = useState(initialStock);
  const [draft, setDraft] = useState(null);
  const [notice, setNotice] = useState('');
  const [error, setError] = useState('');
  const [needsRefresh, setNeedsRefresh] = useState(false);
  const [busy, setBusy] = useState(false);
  const pending = useRef(false);
  const value = draft ?? String(current ?? '');
  const valid = /^\d+$/.test(value) && validStock(Number(value));
  const disabled = !valid || Number(value) === current;
  const invalid = draft !== null && !valid;

  const applyStock = (stock) => {
    setCurrent(stock);
    setDraft(null);
    onStockChange(prodId, buildingId, stock);
  };

  const refresh = async (message) => {
    try {
      // Only this row was rejected. Other drafts retain their original baselines.
      const stocks = await loadStocks(prodId);
      applyStock(stocks.get(buildingId) ?? null);
      setNeedsRefresh(false);
      setError(message);
    } catch {
      setNeedsRefresh(true);
      setError('최신 재고를 확인하지 못했습니다. 다시 조회해 주세요.');
    }
  };

  const handleClick = async () => {
    if (pending.current || (!needsRefresh && disabled)) return;
    pending.current = true;
    setBusy(true);
    setNotice('');
    setError('');
    try {
      if (needsRefresh) {
        await refresh('최신 재고를 확인하고 다시 입력해 주세요.');
        return;
      }
      const saved = await adminApi.upsertProductBuildingStock(
        prodId,
        buildingId,
        {
          stock: Number(value),
          ...(current === null
            ? { expectMissing: true }
            : { expectedStock: current }),
        }
      );
      if (
        !validStock(saved?.stock) ||
        saved.buildingId !== buildingId ||
        saved.prodId !== prodId
      ) {
        throw new Error('저장 결과를 확인하지 못했습니다.');
      }
      applyStock(saved.stock);
      setNotice('저장 완료');
    } catch (err) {
      if (err.errorCode === 'STOCK_CHANGED') {
        await refresh(
          `재고가 변경되었습니다. 입력한 ${value}개는 저장하지 않았습니다. 최신 재고를 확인하고 다시 입력해 주세요.`
        );
      } else if (!err.status || err.status >= 500) {
        await refresh('저장 결과가 불확실합니다. 최신 재고를 확인해 주세요.');
      } else {
        setError(err.message || '재고를 저장하지 못했습니다.');
      }
    } finally {
      pending.current = false;
      setBusy(false);
    }
  };

  return (
    <div className={styles.stockRow} role="group" aria-label={buildingNm}>
      <span className={styles.stockBuildingLabel}>{buildingNm}</span>
      <span className={styles.stockCurrent}>
        {needsRefresh
          ? '확인 필요'
          : current === null
            ? '미등록'
            : `현재: ${current}`}
      </span>
      <input
        aria-label={`${buildingNm} 재고`}
        aria-invalid={invalid}
        type="number"
        min="0"
        max={MAX_STOCK}
        step="1"
        className={styles.stockInput}
        value={value}
        disabled={busy || needsRefresh}
        onChange={(e) => {
          setDraft(e.target.value);
          setNotice('');
          setError('');
        }}
      />
      <button
        type="button"
        className={styles.stockSaveBtn}
        disabled={busy || (!needsRefresh && disabled)}
        onClick={handleClick}
      >
        {busy ? '처리 중' : needsRefresh ? '재고 다시 조회' : '저장'}
      </button>
      {(invalid || error) && (
        <span role="alert" className={styles.stockWarning}>
          {invalid ? '0부터 2,147,483,647까지 정수로 입력해 주세요.' : error}
        </span>
      )}
      {notice && (
        <span role="status" className={styles.stockMsg}>
          {notice}
        </span>
      )}
    </div>
  );
}

export default function BuildingStockPanel({ prodId, onClose, onStockChange }) {
  const [rows, setRows] = useState(null);
  const [error, setError] = useState(false);
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    let active = true;
    setError(false);
    setRows(null);
    Promise.all([loadBuildings(() => active), loadStocks(prodId)])
      .then(([buildings, stocks]) => {
        if (active)
          setRows(
            buildings.map((building) => ({
              building,
              stock: stocks.get(building.buildingId) ?? null,
            }))
          );
      })
      .catch(() => {
        if (active) setError(true);
      });
    return () => {
      active = false;
    };
  }, [prodId, attempt]);

  return (
    <div className={styles.stockPanel}>
      <div className={styles.stockPanelHeader}>
        <span className={styles.stockPanelTitle}>🏢 건물별 재고 편집</span>
        <button
          type="button"
          className={styles.closeBtn}
          onClick={onClose}
          aria-label="재고 편집 닫기"
        >
          ✕
        </button>
      </div>
      {error ? (
        <div className={styles.errorBox} role="alert">
          재고 정보를 불러오지 못했습니다.{' '}
          <button
            type="button"
            className={styles.btnSm}
            onClick={() => setAttempt((n) => n + 1)}
          >
            다시 조회
          </button>
        </div>
      ) : !rows ? (
        <div className={styles.stockLoading}>불러오는 중...</div>
      ) : !rows.length ? (
        <div className={styles.stockEmpty}>등록된 건물이 없습니다.</div>
      ) : (
        <div className={styles.stockList}>
          {rows.map(({ building, stock }) => (
            <StockRow
              key={building.buildingId}
              prodId={prodId}
              building={building}
              initialStock={stock}
              onStockChange={onStockChange}
            />
          ))}
        </div>
      )}
    </div>
  );
}
