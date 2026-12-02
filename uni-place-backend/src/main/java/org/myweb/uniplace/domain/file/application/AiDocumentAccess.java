package org.myweb.uniplace.domain.file.application;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;

import org.myweb.uniplace.domain.file.api.dto.response.FileResponse;
import org.myweb.uniplace.domain.file.domain.enums.FileRefType;
import org.myweb.uniplace.domain.user.domain.entity.User;
import org.myweb.uniplace.domain.user.domain.enums.UserRole;
import org.myweb.uniplace.domain.user.repository.UserRepository;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.myweb.uniplace.global.security.AuthUser;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

@Service
public class AiDocumentAccess {
    private final UserRepository users;
    private final JdbcTemplate jdbc;
    private final int retentionDays;

    public AiDocumentAccess(UserRepository users, JdbcTemplate jdbc,
            @Value("${ai.document.retention-days:30}") int retentionDays) {
        if (retentionDays < 1) {
            throw new IllegalArgumentException("ai.document.retention-days must be positive");
        }
        this.users = users;
        this.jdbc = jdbc;
        this.retentionDays = retentionDays;
    }

    public static boolean isAiDocument(String parentType) {
        return FileRefType.AI_DOCUMENT.dbValue().equals(parentType);
    }

    public void store(Integer fileId, String ownerId, String originalFilename, MultipartFile file) throws IOException {
        if (ownerId != null) {
            if (!StringUtils.hasText(ownerId) || ownerId.length() > 50 || !users.existsById(ownerId)) {
                throw new BusinessException(ErrorCode.BAD_REQUEST);
            }
        } else if (originalFilename.toLowerCase(Locale.ROOT).startsWith("payment_summary_")) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }
        jdbc.update("""
                INSERT INTO private_ai_document_files (file_id, owner_user_id, content, expires_at)
                VALUES (?, ?, ?, TIMESTAMPADD(DAY, ?, UTC_TIMESTAMP(6)))
                """, fileId, ownerId, file.getBytes(), retentionDays);
    }

    /** Returns whether the authorized bytes are in private storage. */
    public boolean authorize(FileResponse meta, AuthUser principal) {
        if (!isAiDocument(meta.getFileParentType())) return false;
        User user = requireAccount(principal);
        var ownership = jdbc.query("""
                SELECT owner_user_id, expires_at <= UTC_TIMESTAMP(6) OR purged_at IS NOT NULL AS expired
                FROM private_ai_document_files WHERE file_id = ?
                """, (row, index) -> new DocumentOwner(row.getString(1), row.getBoolean(2)), meta.getFileId());
        if (!ownership.isEmpty()) {
            var document = ownership.getFirst();
            String ownerId = document.userId();
            if (ownerId == null) {
                requireAdministrator(user);
            } else if (!ownerId.equals(user.getUserId())) {
                throw new BusinessException(ErrorCode.FORBIDDEN);
            }
            if (document.expired()) {
                throw new BusinessException(ErrorCode.AI_DOCUMENT_EXPIRED);
            }
            return true;
        }

        String name = meta.getOriginFilename().toLowerCase(Locale.ROOT);
        if (name.startsWith("purchase_order_") || name.startsWith("billing_report_")) {
            requireAdministrator(user);
            return false;
        }
        // An old filename does not establish who owned a payment summary.
        throw new BusinessException(ErrorCode.FILE_NOT_FOUND);
    }

    public InputStream read(Integer fileId) {
        var files = jdbc.query("""
                SELECT CASE WHEN expires_at IS NULL OR expires_at > UTC_TIMESTAMP(6) THEN content END
                FROM private_ai_document_files WHERE file_id = ?
                """,
                (row, index) -> row.getBytes(1), fileId);
        if (files.isEmpty()) throw new BusinessException(ErrorCode.FILE_NOT_FOUND);
        byte[] content = files.getFirst();
        if (content == null) throw new BusinessException(ErrorCode.AI_DOCUMENT_EXPIRED);
        return new ByteArrayInputStream(content);
    }

    @Scheduled(fixedDelay = 60000)
    public void purgeExpiredContent() {
        jdbc.update("""
                UPDATE private_ai_document_files
                SET content = NULL, purged_at = UTC_TIMESTAMP(6)
                WHERE purged_at IS NULL AND expires_at <= UTC_TIMESTAMP(6)
                ORDER BY expires_at, file_id LIMIT 100
                """);
    }

    public void requireAdministrator(AuthUser principal) {
        requireAdministrator(requireAccount(principal));
    }

    private void requireAdministrator(User user) {
        if (user.getUserRole() != UserRole.admin) throw new BusinessException(ErrorCode.FORBIDDEN);
    }

    private User requireAccount(AuthUser principal) {
        if (principal == null) throw new BusinessException(ErrorCode.UNAUTHORIZED);
        if ("guest".equalsIgnoreCase(principal.getRole())) throw new BusinessException(ErrorCode.FORBIDDEN);
        return users.findById(principal.getUserId()).filter(User::canLogin)
                .orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHORIZED));
    }

    private record DocumentOwner(String userId, boolean expired) {}
}
