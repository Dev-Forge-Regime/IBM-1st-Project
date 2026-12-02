package org.myweb.uniplace.domain.file.application;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;

import lombok.RequiredArgsConstructor;
import org.myweb.uniplace.domain.file.api.dto.response.FileResponse;
import org.myweb.uniplace.domain.file.domain.enums.FileRefType;
import org.myweb.uniplace.domain.user.domain.entity.User;
import org.myweb.uniplace.domain.user.domain.enums.UserRole;
import org.myweb.uniplace.domain.user.repository.UserRepository;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.myweb.uniplace.global.security.AuthUser;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

@Service
@RequiredArgsConstructor
public class AiDocumentAccess {
    private final UserRepository users;
    private final JdbcTemplate jdbc;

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
        jdbc.update("INSERT INTO private_ai_document_files (file_id, owner_user_id, content) VALUES (?, ?, ?)",
                fileId, ownerId, file.getBytes());
    }

    /** Returns whether the authorized bytes are in private storage. */
    public boolean authorize(FileResponse meta, AuthUser principal) {
        if (!isAiDocument(meta.getFileParentType())) return false;
        User user = requireAccount(principal);
        var ownership = jdbc.query("""
                SELECT owner_user_id FROM private_ai_document_files WHERE file_id = ?
                """, (row, index) -> new Owner(row.getString(1)), meta.getFileId());
        if (!ownership.isEmpty()) {
            String ownerId = ownership.getFirst().userId();
            if (ownerId == null) {
                requireAdministrator(user);
            } else if (!ownerId.equals(user.getUserId())) {
                throw new BusinessException(ErrorCode.FORBIDDEN);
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
        var files = jdbc.query("SELECT content FROM private_ai_document_files WHERE file_id = ?",
                (row, index) -> row.getBytes(1), fileId);
        if (files.isEmpty()) throw new BusinessException(ErrorCode.FILE_NOT_FOUND);
        return new ByteArrayInputStream(files.getFirst());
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

    private record Owner(String userId) {}
}
