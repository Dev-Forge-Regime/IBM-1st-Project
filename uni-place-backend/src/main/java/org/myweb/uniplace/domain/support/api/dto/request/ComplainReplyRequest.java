package org.myweb.uniplace.domain.support.api.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import org.myweb.uniplace.domain.support.domain.enums.ComplainStatus;

@Getter
public class ComplainReplyRequest {
    /** 답변 처리 후 변경할 상태 (기본 resolved) */
    private ComplainStatus compSt;

    /** 관리자 답변 내용 */
    @NotBlank
    @Size(max = 2000)
    private String replyCtnt;

    // Omitted by older clients. An empty string means the editor saw no reply.
    @Size(max = 2000)
    private String expectedReplyCtnt;

    private ComplainStatus expectedCompSt;
}
