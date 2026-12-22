// 경로: org/myweb/uniplace/domain/notification/repository/NotificationRepository.java
// ✅ 변경사항: deleteAllReadByReceiverId() JPQL 쿼리 추가
package org.myweb.uniplace.domain.notification.repository;

import org.myweb.uniplace.domain.notification.domain.entity.Notification;
import org.springframework.data.domain.*;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface NotificationRepository extends JpaRepository<Notification, Integer> {

    // Apply the same current-role check before paging, counting and changing read state.
    String VISIBLE = """
        n.receiverId = :receiverId
        and (n.code not in ('COMP_NEW', 'COMP_URGENT', 'QNA_NEW', 'PAY_BATCH_FAIL') or exists (
            select 1 from User u where u.userId = :receiverId
              and u.userRole = 'admin' and u.userSt = 'active' and u.deleteYN <> 'Y'
        ))
        """;

    @Query("select n from Notification n where " + VISIBLE
            + " and (:unreadOnly = false or n.isRead = 'N') order by n.createdAt desc, n.notificationId desc")
    Page<Notification> visible(@Param("receiverId") String receiverId, @Param("unreadOnly") boolean unreadOnly,
                               Pageable pageable);

    @Query("select count(n) from Notification n where " + VISIBLE + " and n.isRead = 'N'")
    long unreadCount(@Param("receiverId") String receiverId);

    @Query("select n from Notification n where " + VISIBLE + " and n.notificationId = :id")
    java.util.Optional<Notification> visibleById(@Param("receiverId") String receiverId, @Param("id") Integer id);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update Notification n set n.isRead = 'Y', n.isReadAt = current_timestamp where " + VISIBLE
            + " and n.isRead = 'N'")
    int markAllRead(@Param("receiverId") String receiverId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("delete from Notification n where " + VISIBLE + " and n.isRead = 'Y'")
    int deleteAllReadByReceiverId(@Param("receiverId") String receiverId);
}
