package org.myweb.uniplace.domain.file.application;

import java.util.List;
import java.util.Map;

import org.myweb.uniplace.domain.file.api.dto.request.FileUploadRequest;
import org.myweb.uniplace.domain.file.api.dto.response.FileResponse;
import org.myweb.uniplace.domain.file.api.dto.response.FileUploadResponse;
import org.myweb.uniplace.global.security.AuthUser;

public interface FileService {

    FileUploadResponse uploadFiles(FileUploadRequest request);
    FileUploadResponse uploadFromApi(FileUploadRequest request, AuthUser principal);
    FileUploadResponse uploadFromAi(FileUploadRequest request, String ownerId);

    // ✅ 일반(조회시 삭제된 파일 제외)
    List<FileResponse> getActiveFiles(String parentType, Integer parentId);

    /** N+1 방지: 여러 parentId의 파일을 한 번에 조회 → Map<parentId, List<FileResponse>> */
    java.util.Map<Integer, List<FileResponse>> getActiveFilesMap(String parentType, List<Integer> parentIds);
    FileResponse getFile(Integer fileId);

    // ✅ 관리자(조회시 삭제된 파일 포함)
    List<FileResponse> getAllFilesForAdmin(String parentType, Integer parentId);
    FileResponse getFileForAdmin(Integer fileId);

    List<FileResponse> listFromApi(String parentType, Integer parentId, AuthUser principal, boolean adminRoute);
    FileResponse getFromApi(Integer fileId, AuthUser principal, boolean adminRoute);
    void deleteByParentFromApi(String parentType, Integer parentId, List<Integer> fileIds, AuthUser principal);
    void deleteByIdsFromApi(List<Integer> fileIds, AuthUser principal);

    void softDeleteFiles(List<Integer> fileIds);
    void softDeleteFilesByParent(String parentType, Integer parentId, List<Integer> fileIds);

    void updateFileOrder(String parentType, Integer parentId, List<Integer> orderedFileIds);
}
