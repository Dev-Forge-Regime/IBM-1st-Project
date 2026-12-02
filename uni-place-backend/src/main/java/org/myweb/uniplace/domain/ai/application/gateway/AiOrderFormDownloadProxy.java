package org.myweb.uniplace.domain.ai.application.gateway;

import java.nio.charset.StandardCharsets;
import org.myweb.uniplace.domain.file.application.AiDocumentAccess;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.myweb.uniplace.global.security.AuthUser;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Component
public class AiOrderFormDownloadProxy {

    private final RestClient aiRestClient;
    private final AiGatewayProperties properties;
    private final AiDocumentAccess aiDocuments;

    @Value("${ai.internal.token:}")
    private String internalToken;

    public AiOrderFormDownloadProxy(
        @Qualifier("aiRestClient") RestClient aiRestClient,
        AiGatewayProperties properties,
        AiDocumentAccess aiDocuments
    ) {
        this.aiRestClient = aiRestClient;
        this.properties = properties;
        this.aiDocuments = aiDocuments;
    }

    public ResponseEntity<ByteArrayResource> download(String fileName, AuthUser me) {
        aiDocuments.requireAdministrator(me);
        if (internalToken.isBlank()) throw new BusinessException(ErrorCode.AI_DOCUMENT_UNAVAILABLE);
        byte[] body = aiRestClient.get()
            .uri(properties.getPaymentOrderFormDownloadPath() + "/{fileName}", fileName)
            .header("X-Internal-Token", internalToken)
            .retrieve()
            .onStatus(status -> status.value() == 404, (request, response) -> {
                throw new BusinessException(ErrorCode.FILE_NOT_FOUND);
            })
            .onStatus(status -> status.value() == 410, (request, response) -> {
                throw new BusinessException(ErrorCode.AI_DOCUMENT_EXPIRED);
            })
            .body(byte[].class);

        byte[] payload = body != null ? body : new byte[0];
        ByteArrayResource resource = new ByteArrayResource(payload);
        return ResponseEntity.ok()
            .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
            .headers(headers -> headers.setContentDisposition(ContentDisposition.attachment()
                .filename(fileName, StandardCharsets.UTF_8).build()))
            .cacheControl(CacheControl.noStore())
            .contentLength(payload.length)
            .body(resource);
    }
}
