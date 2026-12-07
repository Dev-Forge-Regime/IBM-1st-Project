ALTER TABLE inspection
    MODIFY COLUMN inspection_st ENUM('completed','issue_detected','no_change','analysis_failed')
        NOT NULL DEFAULT 'completed' COMMENT '점검 결과 상태',
    ADD COLUMN ai_summary VARCHAR(1000) NULL;
