-- =============================================================
-- 上传链路改造 · tmp/ 前缀 + 确认转正 · 数据库变更
-- 执行库：weave-post
--
-- 改造后：
--   签发阶段不写库——对象先落到 `tmp/` 前缀，未转正的由桶生命周期清理；
--   业务确认时把 tmp/ 对象 copy 到正式 Key，并只登记"已转正"的对象，
--   用于收集"转正成功但业务落库失败"留下的孤儿。
--
-- 旧表 draft_upload_record（签发即登记）已废弃；项目没有存量数据，直接删除。
-- =============================================================

CREATE TABLE IF NOT EXISTS file_object_record (
    id           BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    user_id      BIGINT       NOT NULL COMMENT '归属用户ID',
    purpose      VARCHAR(20)  NOT NULL DEFAULT 'DRAFT' COMMENT '上传用途：DRAFT / AVATAR',
    object_key   VARCHAR(255) NOT NULL COMMENT '正式对象 Key（转正后，不含 tmp/ 前缀）',
    file_size    BIGINT       NULL COMMENT '文件大小（字节）',
    content_type VARCHAR(100) NULL COMMENT '文件 MIME 类型',
    status       VARCHAR(20)  NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING 已转正未引用 / REFERENCED 已被引用',
    created_time DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    updated_time DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_object_key (object_key),
    KEY idx_status_created (status, created_time)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='已转正对象引用记录（tmp/ 转正后的兜底）';

-- 旧登记表：签发即登记的方案已废弃，没有存量数据需要保留
DROP TABLE IF EXISTS draft_upload_record;

-- 核对
SELECT COUNT(*) AS file_object_record_rows FROM file_object_record;
