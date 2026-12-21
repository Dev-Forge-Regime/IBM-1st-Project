package org.myweb.uniplace.domain.community.api.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.LocalDateTime;

import org.myweb.uniplace.domain.community.domain.entity.Reply;
import org.myweb.uniplace.domain.user.domain.entity.User;

import lombok.*;

@Getter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ReplyResponse {

    private Integer replyId;
    private Integer boardId;

    private String userId;
    private boolean mine;
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String realUserId;
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private Integer anonymousNumber;

    private String anonymity;   // "Y" or "N"

    private String replyCtnt;

    private Integer parentId;
    private Integer replyLev;
    private Integer replySeq;

    private long likeCount;
    private boolean likedByMe;

    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    public static ReplyResponse fromEntity(Reply e, long likeCount, boolean likedByMe, User author,
                                           boolean mine, boolean administrator, Integer anonymousNumber) {
        boolean isAnon = e.isAnonymous();

        String displayName = null;
        if (!isAnon) {
            displayName = (author != null && author.getUserNickname() != null && !author.getUserNickname().isBlank())
                    ? author.getUserNickname()
                    : e.getUserId();
        }

        return ReplyResponse.builder()
                .replyId(e.getReplyId())
                .boardId(e.getBoardId())
                .userId(displayName)
                .mine(mine)
                .realUserId(administrator ? e.getUserId() : null)
                .anonymousNumber(isAnon ? anonymousNumber : null)
                .anonymity(e.getAnonymity() != null ? e.getAnonymity() : "N")
                .replyCtnt(e.getReplyCtnt())
                .parentId(e.getParentId())
                .replyLev(e.getReplyLev())
                .replySeq(e.getReplySeq())
                .likeCount(likeCount)
                .likedByMe(likedByMe)
                .createdAt(e.getCreatedAt())
                .updatedAt(e.getUpdatedAt())
                .build();
    }
}
