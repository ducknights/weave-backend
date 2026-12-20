-- =============================================================
-- 内容模型合并 · 单库 DDL
-- 执行库：weave-post
--
-- 目标：草稿不再是独立实体/表，而是统一 Post 聚合的 DRAFT 状态。
--   - post 一张内容表：补审核字段与发布时间；
--   - post_resource 吸收草稿资源的元数据；
--   - draft / draft_resource 废弃（项目没有存量数据，直接删除）。
--
-- 对象存储 Key 由上传链路统一为 {userId}/{uuid}.{ext}，不再有 res/、avatar/ 前缀。
--
-- 注意：ALTER 语句不是幂等的，只在新库/旧结构上执行一次。
-- =============================================================

-- 内容表：放宽正文，补审核字段与发布时间
ALTER TABLE post
    MODIFY COLUMN content TEXT NULL,
    ADD COLUMN review_remark VARCHAR(500) NULL COMMENT '审核备注（驳回原因等）' AFTER status,
    ADD COLUMN reviewer_id BIGINT NULL COMMENT '审核人ID' AFTER review_remark,
    ADD COLUMN published_time DATETIME NULL COMMENT '审核通过、变为 PUBLIC 的时间' AFTER reviewer_id,
    ADD KEY idx_post_status_published (status, published_time);

-- 资源表：放宽路径长度，吸收草稿资源的元数据
ALTER TABLE post_resource
    MODIFY COLUMN resource_path VARCHAR(255) NULL,
    ADD COLUMN file_size BIGINT NULL COMMENT '文件大小（字节）' AFTER resource_path,
    ADD COLUMN content_type VARCHAR(100) NULL COMMENT '文件 MIME 类型' AFTER file_size;

-- 草稿表已并入 post/post_resource，没有存量数据需要迁移
DROP TABLE IF EXISTS draft_resource;
DROP TABLE IF EXISTS draft;

-- 核对
SELECT status, COUNT(*) AS rows_after FROM post GROUP BY status ORDER BY status;
SELECT COUNT(*) AS resources_after FROM post_resource;
