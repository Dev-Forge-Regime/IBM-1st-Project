import { useEffect, useRef, useState } from 'react';
import { NavLink, Outlet } from 'react-router-dom';
import styles from './AdminRoomServiceHub.module.css';
import { propertyApi } from '../../../property/api/propertyApi';
import { api } from '../../../../app/http/axiosInstance';
import { downloadDocument } from '../../../chat/api/downloadDocument';
import { orderFormRegenerationMessage, requestOrderForm } from '../../../chat/api/orderFormApi';
import { newRequestId } from '../../../../shared/utils/requestId';
import RoomServiceDashboard from './AdminRoomServiceDashboard';

export default function AdminServiceHub() {
  const [genLoading, setGenLoading] = useState(false);
  const [buildings, setBuildings] = useState([]);
  const [selectedBuildingId, setSelectedBuildingId] = useState('');
  const generating = useRef(false);
  const pendingForms = useRef(new Map());

  useEffect(() => {
    propertyApi.getBuildings({ page: 1, size: 100 })
      .then((data) => {
        const list = data?.content || data || [];
        setBuildings(Array.isArray(list) ? list : []);
      })
      .catch(() => {});
  }, []);

  const handleGenerateOrder = async () => {
    if (generating.current) return;
    if (!selectedBuildingId) {
      alert('빌딩을 선택해주세요.');
      return;
    }
    generating.current = true;
    setGenLoading(true);
    const buildingId = Number(selectedBuildingId);
    try {
      let form = pendingForms.current.get(buildingId);
      const recoverFirst = Boolean(form);
      if (!form) {
        const suggestRes = await api.post('/ai/payment/order-suggestion', {
          intent: 'PAYMENT_ORDER_SUGGESTION',
          buildingId,
        });
        const suggestData = suggestRes.data;
        const meta = suggestData?.data?.metadata || suggestData?.metadata || {};
        const suggestions = meta.suggestions || [];

        if (!suggestions.length) {
          const answer = suggestData?.data?.answer || suggestData?.answer || '';
          const msg = answer && !/^No /i.test(answer) ? answer : '발주 추천할 품목이 없습니다. 모든 상품의 재고가 충분합니다.';
          alert(msg);
          return;
        }

        const building = buildings.find((item) => Number(item.buildingId) === buildingId);
        form = {
          intent: 'PAYMENT_ORDER_FORM_CREATE',
          requestId: newRequestId(),
          buildingId,
          approved: true,
          approvedItems: suggestions,
          building_nm: building?.buildingNm || '',
          building_addr: building?.buildingAddr || '',
          lessor_nm: building?.buildingLessorNm || '',
          lessor_tel: building?.buildingLessorTel || '',
        };
        pendingForms.current.set(buildingId, form);
      }
      const formData = await requestOrderForm(form, { recoverFirst });
      const fileName = formData.metadata?.file_name;

      if (fileName) {
        await downloadDocument(`/ai/payment/order-form/download/${encodeURIComponent(fileName)}`);
        pendingForms.current.delete(buildingId);
      } else {
        alert(formData.answer || '발주서 생성에 실패했습니다.');
      }
    } catch (e) {
      const regenerationMessage = orderFormRegenerationMessage(e);
      if (regenerationMessage) {
        pendingForms.current.delete(buildingId);
        alert(regenerationMessage);
        return;
      }
      const errData = e?.response?.data;
      console.error('[발주서] 에러:', e?.response?.status, JSON.stringify(errData, null, 2));
      alert(errData?.message || e?.message || '발주서 생성 중 오류가 발생했습니다.');
    } finally {
      generating.current = false;
      setGenLoading(false);
    }
  };

  return (
    <div className={styles.wrap}>
      <div className={styles.topRow}>
        <div className={styles.titleArea}>
          <span className={styles.eyebrow}>Room Service</span>
          <div className={styles.goldLine} />
          <h1 className={styles.title}>룸서비스 관리</h1>
        </div>
        <div className={styles.right}>
          <select
            className={styles.buildingSelect}
            value={selectedBuildingId}
            onChange={(e) => setSelectedBuildingId(e.target.value)}
          >
            <option value="">빌딩 선택</option>
            {buildings.map((b) => (
              <option key={b.buildingId} value={b.buildingId}>
                {b.buildingNm}
              </option>
            ))}
          </select>
          <button
            className={styles.orderFormBtn}
            onClick={handleGenerateOrder}
            disabled={genLoading || !selectedBuildingId}
          >
            {genLoading ? '생성 중…' : '📋 발주서 생성'}
          </button>
        </div>
      </div>

      <div className={styles.dashboardArea}>
        <RoomServiceDashboard />
      </div>

      <div className={styles.tabs}>
        <NavLink
          to="/admin/roomservice/room_orders"
          end
          className={({ isActive }) =>
            `${styles.tab} ${isActive ? styles.tabActive : ''}`
          }
        >
          주문내역
        </NavLink>

        <NavLink
          to="/admin/roomservice/room_products"
          className={({ isActive }) =>
            `${styles.tab} ${isActive ? styles.tabActive : ''}`
          }
        >
          상품
        </NavLink>
      </div>

      <div className={styles.panel}>
        <Outlet />
      </div>
    </div>
  );
}
