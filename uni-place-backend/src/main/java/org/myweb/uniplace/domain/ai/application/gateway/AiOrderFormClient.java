package org.myweb.uniplace.domain.ai.application.gateway;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import java.util.function.Supplier;
import java.util.regex.Pattern;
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
import org.springframework.web.client.RestClientException;

@Component
public class AiOrderFormClient {

    private static final Pattern REQUEST_ID = Pattern.compile("[0-9a-f]{32}");

    private final RestClient aiRestClient;
    private final AiGatewayProperties properties;
    private final AiDocumentAccess aiDocuments;

    @Value("${ai.internal.token:}")
    private String internalToken;

    public AiOrderFormClient(
        @Qualifier("aiRestClient") RestClient aiRestClient,
        AiGatewayProperties properties,
        AiDocumentAccess aiDocuments
    ) {
        this.aiRestClient = aiRestClient;
        this.properties = properties;
        this.aiDocuments = aiDocuments;
    }

    public ResponseEntity<ByteArrayResource> download(String fileName, AuthUser me) {
        requireAccess(me);
        byte[] body = readDocument(() -> aiRestClient.get()
            .uri(properties.getPaymentOrderFormDownloadPath() + "/{fileName}", fileName)
            .header("X-Internal-Token", internalToken)
            .retrieve()
            .onStatus(status -> status.value() == 404, (request, response) -> {
                throw new BusinessException(ErrorCode.FILE_NOT_FOUND);
            })
            .onStatus(status -> status.value() == 410, (request, response) -> {
                throw new BusinessException(ErrorCode.AI_DOCUMENT_EXPIRED);
            })
            .body(byte[].class));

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

    public OrderFormStatus status(String requestId, AuthUser me) {
        requireRequestAccess(requestId, me);
        return readStatus(aiRestClient.get()
            .uri(properties.getPaymentOrderFormStatusPath() + "/{requestId}", requestId), me);
    }

    public OrderFormStatus retryNotification(String requestId, AuthUser me) {
        requireRequestAccess(requestId, me);
        return readStatus(aiRestClient.post()
            .uri(properties.getPaymentOrderFormStatusPath() + "/{requestId}/notification/retry", requestId), me);
    }

    private OrderFormStatus readStatus(RestClient.RequestHeadersSpec<?> request, AuthUser me) {
        OrderFormStatus status = readDocument(() -> request
            .header("X-Internal-Token", internalToken)
            .header("X-Order-Owner", encodeOwner(me.getUserId()))
            .retrieve()
            .onStatus(code -> code.value() == 404, (sent, response) -> {
                throw new BusinessException(ErrorCode.FILE_NOT_FOUND);
            })
            .body(OrderFormStatus.class));
        if (status == null) {
            throw new BusinessException(ErrorCode.AI_DOCUMENT_UNAVAILABLE);
        }
        return status;
    }

    private void requireRequestAccess(String requestId, AuthUser me) {
        requireAccess(me);
        if (!REQUEST_ID.matcher(requestId).matches()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }
    }

    static String encodeOwner(String userId) {
        return Base64.getUrlEncoder().encodeToString(userId.getBytes(StandardCharsets.UTF_8));
    }

    private <T> T readDocument(Supplier<T> request) {
        try {
            return request.get();
        } catch (RestClientException e) {
            throw new BusinessException(ErrorCode.AI_DOCUMENT_UNAVAILABLE);
        }
    }

    private void requireAccess(AuthUser me) {
        aiDocuments.requireAdministrator(me);
        if (internalToken.isBlank()) {
            throw new BusinessException(ErrorCode.AI_DOCUMENT_UNAVAILABLE);
        }
    }

    public record OrderFormStatus(String status, String answer, Map<String, Object> metadata) {}
}
