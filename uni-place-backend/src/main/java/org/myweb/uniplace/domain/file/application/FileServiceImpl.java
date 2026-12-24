package org.myweb.uniplace.domain.file.application;

import java.io.IOException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.myweb.uniplace.domain.file.api.dto.request.FileUploadRequest;
import org.myweb.uniplace.domain.file.api.dto.response.FileResponse;
import org.myweb.uniplace.domain.file.api.dto.response.FileUploadResponse;
import org.myweb.uniplace.domain.file.domain.entity.UploadFile;
import org.myweb.uniplace.domain.file.domain.enums.FileRefType;
import org.myweb.uniplace.domain.file.repository.UploadFileRepository;
import org.myweb.uniplace.domain.support.application.SupportAccess;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.myweb.uniplace.global.storage.StorageService;
import org.myweb.uniplace.global.security.AuthUser;
import org.myweb.uniplace.global.security.CurrentAdministrator;
import org.myweb.uniplace.global.util.FileNameChange;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
@Transactional
public class FileServiceImpl implements FileService {

    private static final String NOT_DELETED = "N";

    private final UploadFileRepository uploadFileRepository;
    private final StorageService storageService;   // 로컬 or S3 자동 주입
    private final AiDocumentAccess aiDocuments;
    private final ContractFileAccess contractFiles;
    private final SupportAccess supportAccess;
    private final CurrentAdministrator currentAdministrator;

    private static final List<String> ALLOWED_EXT = List.of(
            ".png", ".jpg", ".jpeg", ".gif", ".webp",
            ".pdf", ".doc", ".docx", ".xls", ".xlsx", ".ppt", ".pptx",
            ".txt", ".zip"
    );

    private static final long MAX_FILE_SIZE = Integer.MAX_VALUE;

    @Override
    public FileUploadResponse uploadFiles(FileUploadRequest request) {
        return uploadFiles(request, false, null);
    }

    @Override
    public FileUploadResponse uploadFromApi(FileUploadRequest request, AuthUser principal) {
        if (request != null && FileRefType.isSupportAttachment(request.getFileParentType())) {
            supportAccess.authorizeAttachment(request.getFileParentType(), request.getFileParentId(), principal, false, true);
        }
        rejectManagedUpload(request);
        return uploadFiles(request);
    }

    @Override
    public FileUploadResponse uploadFromAi(FileUploadRequest request, String ownerId) {
        rejectManagedUpload(request);
        if (request != null && FileRefType.isSupportAttachment(request.getFileParentType())) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        return uploadFiles(request, true, ownerId);
    }

    private void rejectManagedUpload(FileUploadRequest request) {
        if (request != null && (FileRefType.CONTRACT.matches(request.getFileParentType())
                || FileRefType.INSPECTION.matches(request.getFileParentType()))) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
    }

    private FileUploadResponse uploadFiles(FileUploadRequest request, boolean internal, String ownerId) {
        List<FileResponse> uploaded = new ArrayList<>();

        if (request == null) {
            return FileUploadResponse.builder().files(uploaded).build();
        }

        String parentType = normalizeParentType(request.getFileParentType());
        boolean privateDocument = AiDocumentAccess.isAiDocument(parentType);
        if (privateDocument && !internal) throw new BusinessException(ErrorCode.FORBIDDEN);
        if (!privateDocument && ownerId != null) throw new BusinessException(ErrorCode.BAD_REQUEST);
        Integer parentId = request.getFileParentId();
        if (parentId == null) {
            throw new IllegalArgumentException("fileParentId는 필수입니다.");
        }

        if (request.getFiles() == null || request.getFiles().isEmpty()) {
            return FileUploadResponse.builder()
                    .fileParentType(parentType)
                    .fileParentId(parentId)
                    .files(uploaded)
                    .build();
        }

        List<String[]> stored = new ArrayList<>(); // [relativeDir, fileName] 롤백용

        try {
            for (MultipartFile file : request.getFiles()) {
                if (file == null || file.isEmpty()) continue;

                UploadFile saved = saveSingle(parentType, parentId, file, stored, ownerId);
                var response = FileResponse.fromEntity(saved, storageService);
                uploaded.add(privateDocument || FileRefType.CONTRACT.matches(parentType)
                        || FileRefType.isSupportAttachment(parentType)
                        ? response.withoutStorageLocation() : response);
            }
        } catch (Exception e) {
            // 업로드 성공한 파일 롤백
            for (String[] info : stored) {
                storageService.delete(info[0], info[1]);
            }
            throw (e instanceof RuntimeException) ? (RuntimeException) e : new RuntimeException(e);
        }

        return FileUploadResponse.builder()
                .fileParentType(parentType)
                .fileParentId(parentId)
                .files(uploaded)
                .build();
    }

    @Override
    @Transactional(readOnly = true)
    public List<FileResponse> getActiveFiles(String parentType, Integer parentId) {
        String normalized = normalizeParentType(parentType);
        List<UploadFile> files =
                uploadFileRepository.findByFileParentTypeAndFileParentIdAndDeleteYnOrderBySortOrderAscFileIdAsc(
                        normalized, parentId, NOT_DELETED);
        return files.stream().map(f -> FileResponse.fromEntity(f, storageService)).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public Map<Integer, List<FileResponse>> getActiveFilesMap(String parentType, List<Integer> parentIds) {
        if (parentIds == null || parentIds.isEmpty()) return Map.of();
        String normalized = normalizeParentType(parentType);
        List<UploadFile> all = uploadFileRepository.findActiveByParentTypeAndParentIds(normalized, parentIds);
        return all.stream()
                .collect(Collectors.groupingBy(
                        UploadFile::getFileParentId,
                        Collectors.mapping(f -> FileResponse.fromEntity(f, storageService), Collectors.toList())
                ));
    }

    @Override
    @Transactional(readOnly = true)
    public FileResponse getFile(Integer fileId) {
        UploadFile file = uploadFileRepository.findByFileIdAndDeleteYn(fileId, NOT_DELETED)
                .orElseThrow(() -> new BusinessException(ErrorCode.FILE_NOT_FOUND));
        return FileResponse.fromEntity(file, storageService);
    }

    @Override
    @Transactional(readOnly = true)
    public List<FileResponse> getAllFilesForAdmin(String parentType, Integer parentId) {
        String normalized = normalizeParentType(parentType);
        List<UploadFile> files =
                uploadFileRepository.findByFileParentTypeAndFileParentIdOrderBySortOrderAscFileIdAsc(normalized, parentId);
        return files.stream().map(f -> FileResponse.fromEntity(f, storageService)).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public FileResponse getFileForAdmin(Integer fileId) {
        UploadFile file = uploadFileRepository.findById(fileId)
                .orElseThrow(() -> new BusinessException(ErrorCode.FILE_NOT_FOUND));
        if (FileRefType.requiresAuthenticatedUrl(file.getFileParentType())
                && !NOT_DELETED.equals(file.getDeleteYn())) {
            throw new BusinessException(ErrorCode.FILE_NOT_FOUND);
        }
        return FileResponse.fromEntity(file, storageService);
    }

    @Override
    @Transactional(readOnly = true)
    public List<FileResponse> listFromApi(String parentType, Integer parentId, AuthUser principal, boolean adminRoute) {
        String normalized = normalizeParentType(parentType);
        if (AiDocumentAccess.isAiDocument(normalized)) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        if (FileRefType.CONTRACT.matches(normalized)) {
            var readable = contractFiles.readableAttachments(parentId, principal, adminRoute);
            return getActiveFiles(normalized, parentId).stream()
                    .filter(file -> readable.test(file.getFileId()))
                    .map(FileResponse::withoutStorageLocation).toList();
        } else if (FileRefType.isSupportAttachment(normalized)) {
            supportAccess.authorizeAttachment(normalized, parentId, principal, adminRoute, false);
        } else if (FileRefType.INSPECTION.matches(normalized)) {
            currentAdministrator.require(principal);
        } else {
            return adminRoute ? getAllFilesForAdmin(normalized, parentId) : getActiveFiles(normalized, parentId);
        }
        return getActiveFiles(normalized, parentId).stream().map(FileResponse::withoutStorageLocation).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public FileResponse getFromApi(Integer fileId, AuthUser principal, boolean adminRoute) {
        FileResponse meta = adminRoute ? getFileForAdmin(fileId) : getFile(fileId);
        if (FileRefType.CONTRACT.matches(meta.getFileParentType())) {
            var readable = contractFiles.readableAttachments(meta.getFileParentId(), principal, adminRoute);
            if (!readable.test(fileId)) throw new BusinessException(ErrorCode.FILE_NOT_FOUND);
        } else if (FileRefType.isSupportAttachment(meta.getFileParentType())) {
            supportAccess.authorizeAttachment(meta.getFileParentType(), meta.getFileParentId(), principal, adminRoute, false);
        } else if (FileRefType.INSPECTION.matches(meta.getFileParentType())) {
            currentAdministrator.require(principal);
        }
        return meta;
    }

    @Override
    public void deleteByParentFromApi(String parentType, Integer parentId, List<Integer> fileIds, AuthUser principal) {
        String normalized = normalizeParentType(parentType);
        if (FileRefType.CONTRACT.matches(normalized) || FileRefType.INSPECTION.matches(normalized)) {
            currentAdministrator.require(principal);
        }
        if (AiDocumentAccess.isAiDocument(normalized)) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        if (FileRefType.isSupportAttachment(normalized)) {
            supportAccess.authorizeAttachment(normalized, parentId, principal, false, true);
        }
        softDeleteFilesByParent(normalized, parentId, fileIds);
    }

    @Override
    public void deleteByIdsFromApi(List<Integer> fileIds, AuthUser principal) {
        currentAdministrator.require(principal);
        softDeleteFiles(fileIds);
    }

    @Override
    public void softDeleteFiles(List<Integer> fileIds) {
        if (fileIds == null || fileIds.isEmpty()) return;
        uploadFileRepository.softDeleteByIds(fileIds);
    }

    @Override
    public void softDeleteFilesByParent(String parentType, Integer parentId, List<Integer> fileIds) {
        if (fileIds == null || fileIds.isEmpty()) return;
        String normalized = normalizeParentType(parentType);
        uploadFileRepository.softDeleteByIdsAndParent(fileIds, normalized, parentId);
    }

    @Override
    @Transactional
    public void updateFileOrder(String parentType, Integer parentId, List<Integer> orderedFileIds) {
        if (orderedFileIds == null || orderedFileIds.isEmpty()) return;
        String normalized = normalizeParentType(parentType);
        for (int i = 0; i < orderedFileIds.size(); i++) {
            uploadFileRepository.updateSortOrder(orderedFileIds.get(i), normalized, parentId, i);
        }
    }

    // ── private ──────────────────────────────────────────────────────────────

    private UploadFile saveSingle(
            String parentType,
            Integer parentId,
            MultipartFile file,
            List<String[]> stored,
            String ownerId
    ) throws IOException {

        String original = safeOriginalFilename(file);
        String extension = extractExtension(original);
        validateExtension(extension);

        long size = file.getSize();
        if (size <= 0) throw new IllegalArgumentException("빈 파일은 업로드할 수 없습니다.");
        if (size > MAX_FILE_SIZE) throw new IllegalArgumentException("파일이 너무 큽니다. size=" + size);

        String renamed = FileNameChange.change(original);
        String relativeDir = buildRelativeDir(parentType, parentId);

        UploadFile entity = UploadFile.builder()
                .fileParentType(parentType)
                .fileParentId(parentId)
                .filePath(toUnixPath(relativeDir))
                .originFilename(original)
                .renameFilename(renamed)
                .fileSize((int) size)
                .fileType(extension)
                .build();

        if (AiDocumentAccess.isAiDocument(parentType)) {
            UploadFile saved = uploadFileRepository.save(entity);
            aiDocuments.store(saved.getFileId(), ownerId, original, file);
            return saved;
        }

        storageService.store(file, relativeDir, renamed);
        stored.add(new String[]{relativeDir, renamed});
        return uploadFileRepository.save(entity);
    }

    private String normalizeParentType(String parentType) {
        return FileRefType.from(parentType).dbValue();
    }

    private String buildRelativeDir(String parentType, Integer parentId) {
        LocalDate today = LocalDate.now();
        // 끝 슬래시 없이 반환 → toKey에서 "/" + fileName 으로 결합하여 // 방지
        return String.format("%s/%d/%04d/%02d/%02d",
                parentType, parentId,
                today.getYear(), today.getMonthValue(), today.getDayOfMonth());
    }

    private String safeOriginalFilename(MultipartFile file) {
        String original = file.getOriginalFilename();
        if (original == null || original.isBlank()) original = "unnamed";
        int idx = Math.max(original.lastIndexOf('/'), original.lastIndexOf('\\'));
        if (idx >= 0) original = original.substring(idx + 1);
        return original;
    }

    private String extractExtension(String filename) {
        if (filename == null) return "";
        int idx = filename.lastIndexOf('.');
        if (idx < 0) return "";
        String ext = filename.substring(idx).toLowerCase();
        if (ext.length() > 20) ext = ext.substring(0, 20);
        return ext;
    }

    private void validateExtension(String ext) {
        if (ext == null || ext.isBlank() || ".".equals(ext))
            throw new IllegalArgumentException("확장자가 없는 파일은 업로드할 수 없습니다.");
        if (!ALLOWED_EXT.contains(ext))
            throw new IllegalArgumentException("허용되지 않는 파일 확장자입니다: " + ext);
    }

    private String toUnixPath(String path) {
        return path == null ? null : path.replace("\\", "/");
    }
}
