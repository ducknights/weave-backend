-- =============================================================
-- 上传链路改造 · tmp/ 前缀 + 确认转正 · 数据库变更
-- 执行库：weave-post
--
-- 背景：
--   改造前：签发时就写 draft_upload_record（PENDING），草稿保存时置 REFERENCED，
--           定时任务清理未引用对象。
--   改造后：签发阶段**不写库**——对象先落到 `tmp/` 前缀，未转正的由桶生命周期清理；
--           业务确认时把 tmp/ 对象 copy 到正式前缀，并只登记"已转正"的对象，
--           用于收集"转正成功但业务落库失败"留下的正式前缀孤儿。
--   因此 draft_upload_record 被 file_object_record 取代。
--
-- 幂等：本脚本可重复执行（RENAME 与建表都做了存在性判断）。
-- =============================================================

-- ------------------------------------------------------------
-- 1. 已转正对象引用记录
-- ------------------------------------------------------------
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

-- ------------------------------------------------------------
-- 2. 旧登记表改名留存（新代码不再读写）
--    先判断存在再改名，保证重复执行不报错。
-- ------------------------------------------------------------
SET @legacy_exists := (
    SELECT COUNT(*) FROM information_schema.TABLES
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'draft_upload_record');
SET @legacy_sql := IF(@legacy_exists > 0,
    'RENAME TABLE draft_upload_record TO draft_upload_record_legacy_20261220',
    'SELECT ''draft_upload_record 不存在，跳过'' AS info');
PREPARE stmt FROM @legacy_sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- ------------------------------------------------------------
-- 3. 迁移旧数据（可选）
--    旧记录的 object_name 就是当时的正式 Key（改造前没有 tmp/ 前缀），
--    若库里有存量行，直接按 REFERENCED/PENDING 原样搬进来即可。
-- ------------------------------------------------------------
-- INSERT INTO file_object_record
--     (user_id, purpose, object_key, file_size, content_type, status, created_time, updated_time)
-- SELECT user_id, 'DRAFT', object_name, file_size, content_type, status, created_time, updated_time
-- FROM draft_upload_record_legacy_20261220
-- ON DUPLICATE KEY UPDATE updated_time = VALUES(updated_time);

-- ------------------------------------------------------------
-- 4. 核对
-- ------------------------------------------------------------
SELECT COUNT(*) AS file_object_record_rows FROM file_object_record;
