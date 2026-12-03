package org.myweb.uniplace.domain.ai.exception;

import lombok.Getter;

@Getter
public class AiServiceException extends RuntimeException {

    public enum Reason {
        NOT_CONFIGURED, UPSTREAM_HTTP, TRANSPORT, EMPTY_RESPONSE, INVALID_RESPONSE
    }

    private final Reason reason;
    private final Integer upstreamStatus;

    public AiServiceException(Reason reason) {
        this(reason, null);
    }

    public AiServiceException(int upstreamStatus) {
        this(Reason.UPSTREAM_HTTP, upstreamStatus);
    }

    private AiServiceException(Reason reason, Integer upstreamStatus) {
        super(reason.name());
        this.reason = reason;
        this.upstreamStatus = upstreamStatus;
    }

    public boolean isTransient() {
        if (reason == Reason.TRANSPORT) return true;
        if (upstreamStatus == null) return false;
        return upstreamStatus == 408 || upstreamStatus == 429 || upstreamStatus == 500
            || upstreamStatus == 502 || upstreamStatus == 503 || upstreamStatus == 504;
    }
}
