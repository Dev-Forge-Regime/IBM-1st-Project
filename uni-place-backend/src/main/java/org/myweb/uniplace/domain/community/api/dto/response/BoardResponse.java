package org.myweb.uniplace.domain.community.api.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.LocalDateTime;
import java.util.List;

import org.myweb.uniplace.domain.community.domain.entity.Board;
import org.myweb.uniplace.domain.file.api.dto.response.FileResponse;
import org.myweb.uniplace.domain.user.domain.entity.User;

import lombok.*;

@Getter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class BoardResponse {

    private Integer boardId;
    private String boardTitle;

    private String userId;
    private boolean mine;
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String realUserId;
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String realUserNickname;

    private String boardCtnt;

    private Integer readCount;
    private String code;

    private String anonymity;
    private String importance;
    private LocalDateTime impEndAt;

    private String fileCk;
    private String replyCk;

    private long likeCount;
    private boolean likedByMe;

    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    private List<FileResponse> files;

    public static BoardResponse fromEntity(Board e, List<FileResponse> files, long likeCount,
                                           boolean likedByMe, User author, boolean mine, boolean administrator) {
        String realNickname = (author != null && author.getUserNickname() != null && !author.getUserNickname().isBlank())
                ? author.getUserNickname()
                : e.getUserId();

        String displayName;
        if (e.isAnonymous()) {
            displayName = "익명(글쓴이)";
        } else {
            displayName = realNickname;
        }

        return BoardResponse.builder()
                .boardId(e.getBoardId())
                .boardTitle(e.getBoardTitle())
                .userId(displayName)
                .mine(mine)
                .realUserId(administrator ? e.getUserId() : null)
                .realUserNickname(administrator ? realNickname : null)
                .boardCtnt(e.getBoardCtnt())
                .readCount(e.getReadCount())
                .code(e.getCode())
                .anonymity(e.getAnonymity())
                .importance(e.getImportance())
                .impEndAt(e.getImpEndAt())
                .fileCk(e.getFileCk())
                .replyCk(e.getReplyCk())
                .likeCount(likeCount)
                .likedByMe(likedByMe)
                .createdAt(e.getCreatedAt())
                .updatedAt(e.getUpdatedAt())
                .files(files)
                .build();
    }
}
