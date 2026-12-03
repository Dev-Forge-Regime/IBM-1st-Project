package org.myweb.uniplace.domain.ai.api;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.myweb.uniplace.domain.file.api.dto.request.FileUploadRequest;
import org.myweb.uniplace.domain.file.api.dto.response.FileUploadResponse;
import org.myweb.uniplace.domain.file.application.FileService;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.myweb.uniplace.global.response.ApiResponse;
import org.myweb.uniplace.global.web.RequestIdFilter;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@Slf4j
@RestController
@RequestMapping("/v1/ai/files")
@RequiredArgsConstructor
public class AiFileController {

    private final FileService fileService;

    @Value("${ai.internal.token:}")
    private String internalToken;

    @PostMapping("/upload")
    public ResponseEntity<ApiResponse<FileUploadResponse>> upload(
        @RequestHeader(value = "X-Internal-Token", required = false) String callerToken,
        @RequestParam("fileParentType") String fileParentType,
        @RequestParam("fileParentId") Integer fileParentId,
        @RequestParam(value = "documentOwnerId", required = false) String documentOwnerId,
        @RequestParam("files") List<MultipartFile> files
    ) {
        if (!StringUtils.hasText(internalToken)) {
            throw new BusinessException(ErrorCode.AI_DOCUMENT_UNAVAILABLE);
        }
        if (callerToken == null || !MessageDigest.isEqual(
                internalToken.getBytes(StandardCharsets.UTF_8), callerToken.getBytes(StandardCharsets.UTF_8))) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }

        FileUploadRequest request = FileUploadRequest.builder()
            .fileParentType(fileParentType)
            .fileParentId(fileParentId)
            .files(files)
            .build();

        FileUploadResponse response = fileService.uploadFromAi(request, documentOwnerId);
        log.info("[AiFileController] uploaded request_id={} count={}",
            MDC.get(RequestIdFilter.MDC_KEY), response.getFiles() == null ? 0 : response.getFiles().size());
        return ResponseEntity.ok(ApiResponse.ok(response));
    }
}

