-- =============================================================
-- 内容服务合并 · 单库化 DDL
-- 执行库：weave-post（原 weave-draft 的三张表迁到这里）
--
-- 【历史说明 2026-12-20】这是第一轮“进程/单库合并”的旧基线（draft 还是独立表）。
-- 之后已完成领域真合并：草稿是统一 Post 的 DRAFT 状态，draft/draft_resource 已并入
-- post/post_resource。新环境先执行本脚本作为老基线，再执行 post-content-merge.sql；
-- 已经跑过旧基线的库只需执行 post-content-merge.sql。详见 docs/post-content-merge-plan.md。
--
-- 背景：
--   原 post-service 管 weave-post，draft-service 管 weave-draft，
--   审核通过后靠 2 条 MQ 把草稿"发布"成帖子。
--   合并后两者同库同进程，发布动作变成一次本地事务，
--   因此这三张表必须和 post、post_resource 在同一个库。
--
-- 执行顺序：先执行本脚本，再启动合并后的 post-service。
-- =============================================================

-- ------------------------------------------------------------
-- 1. 草稿表
--    注意列名是 title / updated_time（历史库里是 tittle / update_time，
--    那是拼写错误，实体一直对不上，合并时一并修正）
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS draft (
    draft_id          BIGINT       NOT NULL COMMENT '草稿ID（雪花ID，由 MyBatis-Plus 生成）',
    user_id           BIGINT       NOT NULL COMMENT '作者用户ID',
    club_id           BIGINT       NULL COMMENT '社团ID',
    title             VARCHAR(200) NULL COMMENT '标题',
    content           TEXT         NULL COMMENT '正文',
    status            TINYINT      NOT NULL DEFAULT 1 COMMENT '1 DRAFT / 2 PENDING / 3 APPROVED / 4 REJECTED / 5 ARCHIVED（@EnumValue 存 int）',
    review_remark     VARCHAR(500) NULL COMMENT '审核备注（驳回原因等）',
    reviewer_id       BIGINT       NULL COMMENT '审核人ID',
    published_post_id BIGINT       NULL COMMENT '审核通过后发布生成的帖子ID',
    created_time      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    updated_time      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (draft_id),
    KEY idx_user_status (user_id, status),
    KEY idx_status_updated (status, updated_time)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='草稿与审核流程';

-- ------------------------------------------------------------
-- 2. 草稿资源表
--    若表已存在（从 direct-upload.sql 建过），只需补两个元数据列
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS draft_resource (
    id            BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    draft_id      BIGINT       NOT NULL COMMENT '草稿ID',
    resource_path VARCHAR(255) NOT NULL COMMENT '对象 Key',
    file_size     BIGINT       NULL COMMENT '文件大小（字节）',
    content_type  VARCHAR(100) NULL COMMENT '文件 MIME 类型',
    PRIMARY KEY (id),
    KEY idx_draft_id (draft_id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='草稿资源';

-- 旧表补列（若列已存在会报错，按需跳过）
-- ALTER TABLE draft_resource
--     ADD COLUMN file_size BIGINT NULL COMMENT '文件大小（字节）',
--     ADD COLUMN content_type VARCHAR(100) NULL COMMENT '文件 MIME 类型';

-- ------------------------------------------------------------
-- 3. 直传文件登记表（谁引用谁拥有：留在内容服务，与草稿同库）
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS draft_upload_record (
    id           BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    user_id      BIGINT       NOT NULL COMMENT '上传用户ID',
    object_name  VARCHAR(255) NOT NULL COMMENT '对象 Key',
    file_size    BIGINT       NULL COMMENT '文件大小（字节）',
    content_type VARCHAR(100) NOT NULL COMMENT 'MIME 类型',
    status       VARCHAR(20)  NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/REFERENCED',
    created_time DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    updated_time DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_object_name (object_name),
    KEY idx_status_created (status, created_time)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='直传文件登记表';

-- ------------------------------------------------------------
-- 4. 可选：把 weave-draft 里的历史草稿搬过来
--    本地实测 weave-draft.draft 为 0 行，若你的环境有数据再执行
-- ------------------------------------------------------------
-- INSERT INTO weave_post.draft
--     (draft_id, user_id, club_id, title, content, status,
--      review_remark, reviewer_id, published_post_id, created_time, updated_time)
-- SELECT draft_id, user_id, club_id, tittle, content, status,
--        review_remark, reviewer_id, published_post_id, created_time, update_time
-- FROM weave_draft.draft;

-- ------------------------------------------------------------
-- 5. 清理旧的 MQ 队列（可选，队列上的消息已无人消费）
--    在 RabbitMQ 管理台或命令行执行：
--    rabbitmqctl delete_queue draft_publish_queue
--    rabbitmqctl delete_queue draft_publish_queue_dlq
--    rabbitmqctl delete_queue draft_publish_result_queue
--    rabbitmqctl delete_queue draft_publish_result_queue_dlq
-- ------------------------------------------------------------
