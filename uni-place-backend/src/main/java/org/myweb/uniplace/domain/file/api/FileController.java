package org.myweb.uniplace.domain.file.api;

import java.io.InputStream;
import java.io.FileNotFoundException;
import java.nio.charset.StandardCharsets;
import java.nio.file.NoSuchFileException;
import java.util.List;

import org.myweb.uniplace.domain.file.api.dto.request.FileUploadRequest;
import org.myweb.uniplace.domain.file.api.dto.response.FileResponse;
import org.myweb.uniplace.domain.file.api.dto.response.FileUploadResponse;
import org.myweb.uniplace.domain.file.application.AiDocumentAccess;
import org.myweb.uniplace.domain.file.application.FileService;
import org.myweb.uniplace.domain.file.domain.enums.FileRefType;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.myweb.uniplace.global.response.ApiResponse;
import org.myweb.uniplace.global.security.AuthUser;
import org.myweb.uniplace.global.storage.StorageService;

import org.springframework.core.io.InputStreamResource;
import org.springframework.core.io.Resource;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import lombok.RequiredArgsConstructor;

@RestController
@RequiredArgsConstructor
@RequestMapping("/files")
public class FileController {

    private final FileService fileService;
    private final StorageService storageService;
    private final AiDocumentAccess aiDocuments;

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<FileUploadResponse> upload(@ModelAttribute FileUploadRequest request,
                                                @AuthenticationPrincipal AuthUser me) {
        return ApiResponse.ok(fileService.uploadFromApi(request, me));
    }

    // ── 일반 조회 ────────────────────────────────────────────────────────────

    @GetMapping
    public ApiResponse<List<FileResponse>> list(
            @RequestParam("fileParentType") String parentType,
            @RequestParam("fileParentId") Integer parentId,
            @AuthenticationPrincipal AuthUser me) {
        return ApiResponse.ok(fileService.listFromApi(parentType, parentId, me, false));
    }

    @GetMapping("/{fileId}")
    public ApiResponse<FileResponse> get(@PathVariable("fileId") Integer fileId, @AuthenticationPrincipal AuthUser me) {
        return ApiResponse.ok(visibleMetadata(fileService.getFromApi(fileId, me, false), me));
    }

    @GetMapping("/{fileId}/download")
    public ResponseEntity<Resource> download(@PathVariable("fileId") Integer fileId,
                                             @AuthenticationPrincipal AuthUser me) throws Exception {
        FileResponse meta = fileService.getFromApi(fileId, me, false);
        return buildResponse(meta, me, ContentDisposition.attachment()
                .filename(meta.getOriginFilename(), StandardCharsets.UTF_8).build());
    }

    @GetMapping("/{fileId}/view")
    public ResponseEntity<Resource> view(@PathVariable("fileId") Integer fileId,
                                         @AuthenticationPrincipal AuthUser me) throws Exception {
        FileResponse meta = fileService.getFromApi(fileId, me, false);
        return buildResponse(meta, me, ContentDisposition.inline()
                .filename(meta.getOriginFilename(), StandardCharsets.UTF_8).build());
    }

    // ── 삭제 ─────────────────────────────────────────────────────────────────

    @DeleteMapping
    public ApiResponse<Void> deleteByParent(
            @RequestParam("fileParentType") String parentType,
            @RequestParam("fileParentId") Integer parentId,
            @RequestBody(required = false) List<Integer> fileIds,
            @AuthenticationPrincipal AuthUser me) {
        fileService.deleteByParentFromApi(parentType, parentId, fileIds, me);
        return ApiResponse.ok();
    }

    @DeleteMapping("/admin")
    public ApiResponse<Void> deleteByIds(@RequestBody(required = false) List<Integer> fileIds,
                                         @AuthenticationPrincipal AuthUser me) {
        fileService.deleteByIdsFromApi(fileIds, me);
        return ApiResponse.ok();
    }

    // ── 관리자 조회 ──────────────────────────────────────────────────────────

    @GetMapping("/admin")
    public ApiResponse<List<FileResponse>> adminList(
            @RequestParam("fileParentType") String parentType,
            @RequestParam("fileParentId") Integer parentId,
            @AuthenticationPrincipal AuthUser me) {
        return ApiResponse.ok(fileService.listFromApi(parentType, parentId, me, true));
    }

    @GetMapping("/admin/{fileId}")
    public ApiResponse<FileResponse> adminGet(@PathVariable("fileId") Integer fileId,
                                              @AuthenticationPrincipal AuthUser me) {
        return ApiResponse.ok(visibleMetadata(fileService.getFromApi(fileId, me, true), me));
    }

    @GetMapping("/admin/{fileId}/download")
    public ResponseEntity<Resource> adminDownload(@PathVariable("fileId") Integer fileId,
                                                  @AuthenticationPrincipal AuthUser me) throws Exception {
        FileResponse meta = fileService.getFromApi(fileId, me, true);
        return buildResponse(meta, me, ContentDisposition.attachment()
                .filename(meta.getOriginFilename(), StandardCharsets.UTF_8).build());
    }

    @GetMapping("/admin/{fileId}/view")
    public ResponseEntity<Resource> adminView(@PathVariable("fileId") Integer fileId,
                                              @AuthenticationPrincipal AuthUser me) throws Exception {
        FileResponse meta = fileService.getFromApi(fileId, me, true);
        return buildResponse(meta, me, ContentDisposition.inline()
                .filename(meta.getOriginFilename(), StandardCharsets.UTF_8).build());
    }

    // ── private ──────────────────────────────────────────────────────────────

    private boolean isPrivateFile(FileResponse meta) {
        return FileRefType.requiresAuthenticatedUrl(meta.getFileParentType());
    }

    private FileResponse visibleMetadata(FileResponse meta, AuthUser me) {
        aiDocuments.authorize(meta, me);
        return isPrivateFile(meta) ? meta.withoutStorageLocation() : meta;
    }

    private ResponseEntity<Resource> buildResponse(FileResponse meta, AuthUser me, ContentDisposition disposition)
            throws Exception {
        boolean privateContent = aiDocuments.authorize(meta, me);
        InputStream is;
        try {
            is = privateContent
                    ? aiDocuments.read(meta.getFileId())
                    : storageService.read(meta.getFilePath(), meta.getRenameFilename());
        } catch (FileNotFoundException | NoSuchFileException e) {
            throw new BusinessException(ErrorCode.FILE_NOT_FOUND);
        }
        InputStreamResource resource = new InputStreamResource(is);

        HttpHeaders headers = new HttpHeaders();
        headers.setContentDisposition(disposition);
        headers.setContentType(guessMediaType(meta.getFileType()));
        if (isPrivateFile(meta)) {
            headers.setCacheControl(CacheControl.noStore());
            headers.set("X-Content-Type-Options", "nosniff");
        }

        return ResponseEntity.ok().headers(headers).body(resource);
    }

    private MediaType guessMediaType(String ext) {
        if (ext == null || ext.isBlank()) return MediaType.APPLICATION_OCTET_STREAM;
        String v = ext.trim().toLowerCase();
        if (v.startsWith(".")) v = v.substring(1);
        return switch (v) {
            case "png"        -> MediaType.IMAGE_PNG;
            case "jpg","jpeg" -> MediaType.IMAGE_JPEG;
            case "gif"        -> MediaType.IMAGE_GIF;
            case "webp"       -> MediaType.parseMediaType("image/webp");
            case "pdf"        -> MediaType.APPLICATION_PDF;
            case "txt"        -> MediaType.TEXT_PLAIN;
            default           -> MediaType.APPLICATION_OCTET_STREAM;
        };
    }
}
