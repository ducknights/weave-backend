-- ============================================================================
-- auth-service + user-service 单表合并：开发环境重建脚本
-- ----------------------------------------------------------------------------
-- 适用：项目仍处于开发阶段，账号、资料、角色绑定及令牌都无需保留的开发库。
-- 破坏性：会删除旧 users、user_info 与四张 RBAC 表及其中的数据。
-- 不处理：其他业务表（关系、互动等）中可能引用旧用户 ID 的数据；
--         如需保持整个开发库自洽，请直接重建一个空的 weave-user 库后再执行。
-- 不在应用启动时自动执行；由开发人员显式运行。
-- ============================================================================

CREATE DATABASE IF NOT EXISTS `weave-user`
    DEFAULT CHARACTER SET utf8mb4
    COLLATE utf8mb4_0900_ai_ci;

USE `weave-user`;

SET FOREIGN_KEY_CHECKS = 0;
DROP TABLE IF EXISTS `role_permissions`;
DROP TABLE IF EXISTS `user_roles`;
DROP TABLE IF EXISTS `permissions`;
DROP TABLE IF EXISTS `roles`;
DROP TABLE IF EXISTS `user_info`;
DROP TABLE IF EXISTS `users`;
SET FOREIGN_KEY_CHECKS = 1;

-- 账号身份与公开资料唯一主表。
-- 认证 mapper 只读写 id/email/password；资料 mapper 不声明 password。
CREATE TABLE `users` (
    `id`          BIGINT       NOT NULL AUTO_INCREMENT COMMENT '用户ID，全站唯一',
    `email`       VARCHAR(255) NOT NULL COMMENT '登录邮箱；全表唯一',
    `password`    VARCHAR(100) NOT NULL COMMENT 'BCrypt 密码密文，不进入资料 DTO',
    `name`        VARCHAR(64)  NOT NULL DEFAULT '' COMMENT '昵称；注册后设置为 用户{id}',
    `avatar`      VARCHAR(512)          DEFAULT NULL COMMENT '头像对象 Key',
    `gender`      TINYINT               DEFAULT NULL COMMENT '0=女 1=男 2=其他',
    `birthday`    DATE                  DEFAULT NULL COMMENT '生日',
    `address`     VARCHAR(255)          DEFAULT NULL COMMENT '地址',
    `motto`       VARCHAR(255)          DEFAULT NULL COMMENT '个性签名',
    `create_time` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `update_time` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_users_email` (`email`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='统一账号表：认证凭证与公开资料';

-- RBAC 关联表保留独立模型，以下四张表只放角色权限关系，不承载用户资料。
CREATE TABLE `roles` (
    `id`          BIGINT       NOT NULL AUTO_INCREMENT,
    `name`        VARCHAR(64)  NOT NULL,
    `description` VARCHAR(255)          DEFAULT NULL,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_roles_name` (`name`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE `permissions` (
    `id`          BIGINT       NOT NULL AUTO_INCREMENT,
    `name`        VARCHAR(128) NOT NULL,
    `description` VARCHAR(255)          DEFAULT NULL,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_permissions_name` (`name`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE `user_roles` (
    `id`      BIGINT NOT NULL AUTO_INCREMENT,
    `user_id` BIGINT NOT NULL,
    `role_id` BIGINT NOT NULL,
    `club_id` BIGINT DEFAULT NULL COMMENT '社团域角色所属社团；账号默认角色为空',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uniq_user_role_section` (`user_id`, `role_id`, `club_id`),
    KEY `idx_user_roles_user` (`user_id`),
    KEY `idx_user_roles_role` (`role_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE `role_permissions` (
    `id`            BIGINT NOT NULL AUTO_INCREMENT,
    `role_id`       BIGINT NOT NULL,
    `permission_id` BIGINT NOT NULL,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_role_permissions` (`role_id`, `permission_id`),
    KEY `idx_role_permissions_permission` (`permission_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- AuthMapper.insertUserRole 固定写入 role_id=2；必须存在该默认角色。
-- 其余角色/权限种子按实际开发需要另行维护，不在合并脚本里伪造业务授权。
INSERT INTO `roles` (`id`, `name`, `description`)
VALUES (2, 'USER', '普通用户');
