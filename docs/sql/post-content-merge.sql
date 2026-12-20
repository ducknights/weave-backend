-- =============================================================
-- draft/post 领域模型真合并 · 数据迁移脚本（一次性）
-- 目标库：weave-post
--
-- 目标：草稿不再是一个独立实体/表，而是统一 Post 聚合的 DRAFT 状态。
--   - weave-post.post 一张内容表：原 post 的 125 条已发布内容保持 post_id 与 status 不变；
--     未发布的 draft 行沿用 draft_id 作为 post_id 搬入 post；
--   - draft_resource 搬入 post_resource（补 file_size/content_type）；
--   - 旧表改名为 *_legacy_20261220 留存，不立即 DROP；
--   - draft_upload_record 不动（按 object_name/user_id 登记，不引用 draft_id）。
--
-- 对应方案：docs/post-content-merge-plan.md（§4）
-- 注意：执行前停 post-service；先做 mysqldump 备份。DDL 在 MySQL 会隐式提交，不能靠事务回滚。
-- =============================================================

-- ------------------------------------------------------------
-- 0. 执行前预检：下面每一项都必须返回 0（或在注释中说明）
-- ------------------------------------------------------------
SELECT 'draft_id_collides_with_post_id' AS check_item, COUNT(*) AS bad_rows
FROM draft d JOIN post p ON p.post_id = d.draft_id;

SELECT 'draft_title_null' AS check_item, COUNT(*) AS bad_rows
FROM draft WHERE title IS NULL;

-- 只允许 DRAFT(1)/PENDING(2)/REJECTED(4)/ARCHIVED(5)。
-- APPROVED(3) 只是旧事务内的瞬时状态，理论上不会落库；出现即需人工核对。
SELECT 'unexpected_draft_status' AS check_item, COUNT(*) AS bad_rows
FROM draft WHERE status NOT IN (1, 2, 4, 5);

SELECT 'unpublished_draft_has_published_post_id' AS check_item, COUNT(*) AS bad_rows
FROM draft WHERE status IN (1, 2, 4) AND published_post_id IS NOT NULL;

SELECT 'archived_draft_without_post' AS check_item, COUNT(*) AS bad_rows
FROM draft d
WHERE d.status = 5
  AND (d.published_post_id IS NULL
       OR NOT EXISTS (SELECT 1 FROM post p WHERE p.post_id = d.published_post_id));

-- ------------------------------------------------------------
-- 1. 备份（任选其一，建议都做）
-- ------------------------------------------------------------
-- mysqldump -h127.0.0.1 -uroot -p --databases `weave-post` > weave-post_before_merge.sql
--
-- CREATE TABLE post_bak_20261220 LIKE post;
-- INSERT INTO post_bak_20261220 SELECT * FROM post;
-- CREATE TABLE post_resource_bak_20261220 LIKE post_resource;
-- INSERT INTO post_resource_bak_20261220 SELECT * FROM post_resource;

-- ------------------------------------------------------------
-- 2. 表结构
-- ------------------------------------------------------------
-- 内容表：放宽正文，补审核字段与发布时间。
-- status 已有值 1 PUBLIC / 2 HIDDEN / 3 DELETED 保持不动；草稿态用 4/5/6。
ALTER TABLE post
    MODIFY COLUMN content TEXT NULL,
    ADD COLUMN review_remark VARCHAR(500) NULL COMMENT '审核备注（驳回原因等）' AFTER status,
    ADD COLUMN reviewer_id BIGINT NULL COMMENT '审核人ID' AFTER review_remark,
    ADD COLUMN published_time DATETIME NULL COMMENT '审核通过、变为 PUBLIC 的时间' AFTER reviewer_id,
    ADD KEY idx_post_status_published (status, published_time);

-- 已有已发布帖子的发布时间回填为原创建时间（旧逻辑里 created_time 就是发帖时间）
UPDATE post SET published_time = created_time WHERE published_time IS NULL;

-- 资源表：放宽路径长度（原 100 比 draft_resource 的 255 窄），吸收草稿资源的元数据
ALTER TABLE post_resource
    MODIFY COLUMN resource_path VARCHAR(255) NULL,
    ADD COLUMN file_size BIGINT NULL COMMENT '文件大小（字节）' AFTER resource_path,
    ADD COLUMN content_type VARCHAR(100) NULL COMMENT '文件 MIME 类型' AFTER file_size;

-- ------------------------------------------------------------
-- 3. 已归档草稿（status=5 ARCHIVED）：只把审核信息补回它对应的 post
--    不重新插入内容；内容以 post 当前快照为准（可能已被 updatePost 编辑过）；
--    post_resource 已是权威资源，不再复制 draft_resource。
-- ------------------------------------------------------------
UPDATE post p
JOIN draft d ON d.status = 5 AND d.published_post_id = p.post_id
SET p.reviewer_id   = COALESCE(p.reviewer_id, d.reviewer_id),
    p.review_remark = COALESCE(p.review_remark, d.review_remark);

-- ------------------------------------------------------------
-- 4. 未发布草稿（DRAFT/PENDING/REJECTED -> 4/5/6）搬进 post，沿用 draft_id 作为 post_id
--    注：旧 draft.status 1→4(DRAFT), 2→5(PENDING), 4→6(REJECTED)
-- ------------------------------------------------------------
INSERT INTO post
    (post_id, user_id, club_id, title, content, status,
     review_remark, reviewer_id, published_time,
     view_count, like_count, collect_count, comment_count,
     created_time, updated_time)
SELECT d.draft_id, d.user_id, d.club_id, d.title, d.content,
       CASE d.status WHEN 1 THEN 4 WHEN 2 THEN 5 WHEN 4 THEN 6 END,
       d.review_remark, d.reviewer_id, NULL,
       0, 0, 0, 0, d.created_time, d.updated_time
FROM draft d
WHERE d.status IN (1, 2, 4);

-- 未发布草稿的资源搬入统一资源表（带元数据）
INSERT INTO post_resource (post_id, resource_path, file_size, content_type)
SELECT r.draft_id, r.resource_path, r.file_size, r.content_type
FROM draft_resource r
JOIN draft d ON d.draft_id = r.draft_id
WHERE d.status IN (1, 2, 4);

-- ------------------------------------------------------------
-- 5. 旧表改名留存（不直接 DROP；新代码不再读它们）
--    稳定运行后再手工 DROP TABLE draft_legacy_20261220, draft_resource_legacy_20261220;
-- ------------------------------------------------------------
RENAME TABLE draft TO draft_legacy_20261220,
             draft_resource TO draft_resource_legacy_20261220;

-- ------------------------------------------------------------
-- 6. 迁移后核对（预期：post 行数 = 原 post 125 + 未发布草稿数）
-- ------------------------------------------------------------
SELECT status, COUNT(*) AS rows_after
FROM post
GROUP BY status
ORDER BY status;

SELECT COUNT(*) AS public_posts_should_be_125
FROM post
WHERE status = 1;

SELECT COUNT(*) AS resources_after
FROM post_resource;

-- 可选：如果按 §1 建了 post_bak_20261220，再跑这条确认旧已发布帖 ID 一个都没少（结果应为 0）
-- SELECT COUNT(*) AS lost_existing_posts
-- FROM post_bak_20261220 b
-- WHERE NOT EXISTS (SELECT 1 FROM post p WHERE p.post_id = b.post_id);
