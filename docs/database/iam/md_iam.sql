-- ============================================================
-- md-iam 中心库 DDL（统一用户鉴权）
-- 库名建议 md_iam；utf8mb4
-- ============================================================

-- 接入平台表，存储所有子平台信息
CREATE TABLE IF NOT EXISTS platform (
    id            BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    code          VARCHAR(32)  NOT NULL COMMENT '平台唯一编码：agent/data/personnel',
    name          VARCHAR(64)  NOT NULL COMMENT '平台名称',
    icon          VARCHAR(255) DEFAULT NULL COMMENT '平台图标',
    -- 页面路径与接口前缀是两件事，必须分两列放：
    --   门户点卡片跳的是**页面**（/data/，入口 nginx 托管的 md-data-hub 静态资源）；
    --   网关路由的是**接口**（/data-platform/**，data-platform 服务的 context-path）。
    -- 以前只有 route_prefix 一列，想同时表达这两件事，值还停在老前缀（/data/**、/agent/**）——
    -- 照着它去配 nginx 或网关，就会把页面路径当成接口前缀，而且哪里都不报错。
    home_path     VARCHAR(64)  NOT NULL COMMENT '门户跳转的页面路径：/data/',
    api_prefix    VARCHAR(64)  NOT NULL COMMENT '网关路由前缀：/data-platform/**',
    callback_url  VARCHAR(255) DEFAULT NULL COMMENT '外部平台跳转地址（同域部署时留空，用 home_path）',
    status        TINYINT      NOT NULL DEFAULT 1 COMMENT '1=启用 0=禁用',
    sort          INT          NOT NULL DEFAULT 0 COMMENT '排序',
    created_at    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_code (code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='接入平台表';

-- 初始化默认平台
-- ON DUPLICATE KEY UPDATE：本文件要能被反复执行（新装、改名字、补表），
-- 不带这句第二次跑就会死在 uk_code 上。
-- 三个平台的编码（code）就是 JWT 里的 platforms claim，也是网关 platform-prefixes 的值，
-- 改名会让门户卡片、网关准入、user_platform 三处同时错位，不要动。
INSERT INTO platform (code, name, home_path, api_prefix, status, sort) VALUES
('personnel', '人事平台', '/personnel/', '/personnel-platform/**', 1, 1),
('agent', 'Agent智能平台', '/agent/', '/agent-platform/**', 1, 2),
('data', '数据平台', '/data/', '/data-platform/**', 1, 3)
ON DUPLICATE KEY UPDATE name = VALUES(name), home_path = VALUES(home_path),
    api_prefix = VALUES(api_prefix), sort = VALUES(sort);

-- 注意：本文件是**新装**用的 DDL，CREATE TABLE IF NOT EXISTS 不会给已存在的表补列。
-- 老库（还只有 route_prefix 那一列的）必须先跑
--   docs/database/iam/migrations/2026-09-23__platform_home_path_api_prefix.sql
-- 否则上面这条 INSERT 会报 "Unknown column 'home_path'"。

CREATE TABLE IF NOT EXISTS platform_user (
    id            BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    username      VARCHAR(64)  DEFAULT NULL COMMENT '本地登录名；纯 SSO 用户可为空',
    password_hash VARCHAR(60)  DEFAULT NULL COMMENT 'BCrypt 口令散列；SSO-only 用户为空',
    display_name  VARCHAR(64)  NOT NULL COMMENT '展示名',
    avatar        VARCHAR(255) DEFAULT NULL,
    role          VARCHAR(24)  NOT NULL DEFAULT 'VIEWER' COMMENT '全局角色：SUPER_ADMIN/ADMIN/VIEWER（与代码里的 @PreAuthorize 词表一致）',
    permission_version INT     NOT NULL DEFAULT 1 COMMENT '权限版本号，变更时+1实现权限即时失效',
    status        TINYINT      NOT NULL DEFAULT 1 COMMENT '1=启用 0=禁用',
    last_login_at DATETIME     DEFAULT NULL,
    created_at    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_username (username)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='平台用户（根身份）';

CREATE TABLE IF NOT EXISTS user_identity (
    id           BIGINT      NOT NULL AUTO_INCREMENT,
    user_id      BIGINT      NOT NULL COMMENT 'platform_user.id',
    provider     VARCHAR(16) NOT NULL COMMENT '登录源：local/feishu/wecom/sms',
    external_uid VARCHAR(64) NOT NULL COMMENT 'open_id(userid/手机号)',
    linked_at    DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_provider_uid (provider, external_uid),
    KEY idx_user_id (user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='第三方/本地身份绑定';

CREATE TABLE IF NOT EXISTS user_platform (
    id        BIGINT      NOT NULL AUTO_INCREMENT,
    user_id   BIGINT      NOT NULL COMMENT 'platform_user.id',
    platform  VARCHAR(32) NOT NULL COMMENT '平台编码：关联platform.code',
    role      VARCHAR(24) NOT NULL DEFAULT 'VIEWER' COMMENT '平台内角色：写进 JWT 的 platform_roles claim，网关粗准入+本平台细授权用',
    created_at DATETIME   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME   NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_user_platform (user_id, platform)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='平台成员关联（用户有权限进入哪些平台）';

-- 预留RBAC表（后续细粒度权限使用，当前无逻辑）
CREATE TABLE IF NOT EXISTS iam_role (
    id        BIGINT      NOT NULL AUTO_INCREMENT,
    platform  VARCHAR(32) NOT NULL DEFAULT 'system' COMMENT '所属平台，system为全局角色',
    code      VARCHAR(64) NOT NULL COMMENT '角色编码',
    name      VARCHAR(64) NOT NULL COMMENT '角色名称',
    description VARCHAR(255) DEFAULT NULL COMMENT '角色说明',
    built_in  TINYINT     NOT NULL DEFAULT 0 COMMENT '1=内置角色，不允许删除',
    status    TINYINT     NOT NULL DEFAULT 1,
    created_at DATETIME   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME   NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_platform_code (platform, code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='角色表（预留）';

CREATE TABLE IF NOT EXISTS iam_permission (
    id        BIGINT      NOT NULL AUTO_INCREMENT,
    platform  VARCHAR(32) NOT NULL COMMENT '所属平台',
    code      VARCHAR(128) NOT NULL COMMENT '权限编码（菜单/按钮/接口）',
    name      VARCHAR(128) NOT NULL COMMENT '权限名称',
    type      VARCHAR(16)  NOT NULL COMMENT '类型：menu/button/api',
    parent_id BIGINT       DEFAULT 0,
    sort      INT          DEFAULT 0,
    status    TINYINT      NOT NULL DEFAULT 1,
    built_in  TINYINT      NOT NULL DEFAULT 0 COMMENT '1=代码注册的内置权限',
    created_at DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_platform_code (platform, code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='权限表（预留）';

CREATE TABLE IF NOT EXISTS user_role (
    id        BIGINT NOT NULL AUTO_INCREMENT,
    user_id   BIGINT NOT NULL,
    role_id   BIGINT NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_user_role (user_id, role_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户角色关联（预留）';

CREATE TABLE IF NOT EXISTS role_permission (
    id            BIGINT NOT NULL AUTO_INCREMENT,
    role_id       BIGINT NOT NULL,
    permission_id BIGINT NOT NULL,
    created_at    DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_role_permission (role_id, permission_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='角色权限关联（预留）';

-- ============================================================
-- RBAC 内置角色与权限
-- ============================================================

INSERT INTO iam_role (platform, code, name, description, built_in, status) VALUES
('agent', 'AGENT_USER', 'Agent 用户', '使用被授权的 Agent 和工具', 1, 1),
('agent', 'AGENT_OPERATOR', 'Agent 维护员', '维护 Agent、工具组和权限规则', 1, 1),
('agent', 'AGENT_APPROVER', 'Agent 审批员', '审批被授权的 Agent 工具调用', 1, 1),
('agent', 'AGENT_ADMIN', 'Agent 管理员', '维护 Agent 平台全部能力', 1, 1),
('data', 'DATA_VIEWER', '数据查看员', '查看数据平台指标', 1, 1),
('data', 'DATA_OPERATOR', '数据维护员', '维护数据指标和同步配置', 1, 1),
('data', 'DATA_ADMIN', '数据平台管理员', '维护数据平台成员与角色', 1, 1),
('personnel', 'PERSONNEL_USER', '人事平台用户', '查看授权的人事信息', 1, 1),
('personnel', 'PERSONNEL_ADMIN', '人事平台管理员', '维护全局用户、平台成员和审计', 1, 1)
ON DUPLICATE KEY UPDATE
    name = VALUES(name),
    description = VALUES(description),
    built_in = VALUES(built_in);

INSERT INTO iam_permission (platform, code, name, type, sort, built_in, status) VALUES
('agent', 'agent:use', '使用 Agent', 'api', 10, 1, 1),
('agent', 'agent:manage', '维护 Agent', 'api', 20, 1, 1),
('agent', 'tool_group:manage', '维护工具组', 'api', 30, 1, 1),
('agent', 'permission_rule:manage', '维护权限规则', 'api', 40, 1, 1),
('agent', 'approval:review', '处理工具审批', 'api', 50, 1, 1),
('agent', 'approval:manage', '维护审批策略', 'api', 60, 1, 1),
('agent', 'access:member:read', '查看 Agent 平台成员', 'api', 70, 1, 1),
('agent', 'access:role:manage', '维护 Agent 平台角色', 'api', 80, 1, 1),
('agent', 'access:resource_grant:manage', '维护 Agent 资源授权', 'api', 90, 1, 1),
('data', 'data:read', '查看数据平台', 'api', 10, 1, 1),
('data', 'data:manage', '维护数据平台', 'api', 20, 1, 1),
('data', 'access:member:read', '查看 Data 平台成员', 'api', 30, 1, 1),
('data', 'access:role:manage', '维护 Data 平台角色', 'api', 40, 1, 1),
('personnel', 'personnel:read', '查看人事平台', 'api', 10, 1, 1),
('personnel', 'user:read', '查看全局用户', 'api', 20, 1, 1),
('personnel', 'user:manage', '维护全局用户', 'api', 30, 1, 1),
('personnel', 'platform_member:manage', '维护平台成员', 'api', 40, 1, 1),
('personnel', 'access:role:manage', '维护人事平台角色', 'api', 50, 1, 1),
('personnel', 'audit:read', '查看平台审计', 'api', 60, 1, 1)
ON DUPLICATE KEY UPDATE
    name = VALUES(name),
    type = VALUES(type),
    sort = VALUES(sort),
    built_in = VALUES(built_in);

INSERT IGNORE INTO role_permission (role_id, permission_id)
SELECT r.id, p.id
FROM iam_role r
JOIN iam_permission p ON p.platform = r.platform
WHERE (r.platform = 'agent' AND r.code = 'AGENT_USER' AND p.code = 'agent:use')
   OR (r.platform = 'agent' AND r.code = 'AGENT_OPERATOR'
       AND p.code IN ('agent:use', 'agent:manage', 'tool_group:manage', 'permission_rule:manage',
                      'access:member:read', 'access:resource_grant:manage'))
   OR (r.platform = 'agent' AND r.code = 'AGENT_APPROVER'
       AND p.code IN ('agent:use', 'approval:review'))
   OR (r.platform = 'agent' AND r.code = 'AGENT_ADMIN')
   OR (r.platform = 'data' AND r.code = 'DATA_VIEWER' AND p.code = 'data:read')
   OR (r.platform = 'data' AND r.code = 'DATA_OPERATOR'
       AND p.code IN ('data:read', 'data:manage'))
   OR (r.platform = 'data' AND r.code = 'DATA_ADMIN')
   OR (r.platform = 'personnel' AND r.code = 'PERSONNEL_USER'
       AND p.code IN ('personnel:read', 'user:read'))
   OR (r.platform = 'personnel' AND r.code = 'PERSONNEL_ADMIN');

-- ============================================================
-- 令牌生命周期：刷新票 + 访问票黑名单
-- ============================================================

-- 刷新票。库里存的是 token 的 SHA-256，不存明文：库被看到也不能直接拿去换票。
-- 每次刷新都轮换（旧票写 revoked_at + replaced_by_hash），这样一张票被重放时
-- 能立刻发现，并且能顺着 replaced_by_hash 把整条链作废。
CREATE TABLE IF NOT EXISTS refresh_token (
    id               BIGINT      NOT NULL AUTO_INCREMENT,
    user_id          BIGINT      NOT NULL COMMENT 'platform_user.id',
    token_hash       CHAR(64)    NOT NULL COMMENT '刷新票的 SHA-256 十六进制',
    auth_provider    VARCHAR(16) NOT NULL DEFAULT 'local' COMMENT '签发时的登录方式',
    issued_at        DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    expires_at       DATETIME    NOT NULL COMMENT '过期时间',
    revoked_at       DATETIME    DEFAULT NULL COMMENT '作废时间：轮换/登出/重放检测',
    replaced_by_hash CHAR(64)    DEFAULT NULL COMMENT '轮换出的新票散列，用于回溯链条',
    revoke_reason    VARCHAR(24) DEFAULT NULL COMMENT 'rotate/logout/reuse',
    PRIMARY KEY (id),
    UNIQUE KEY uk_token_hash (token_hash),
    KEY idx_user (user_id),
    KEY idx_expires (expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='刷新票（仅存散列，一次一换）';

-- 访问票黑名单。只装"提前作废"的 jti（登出、禁用账号、权限变更后踢下线），
-- 行数≈有效期内被作废的票数，不随登录量增长；expires_at 过后即可清理。
--
-- 时间列一律由应用写入，不用 DEFAULT CURRENT_TIMESTAMP：库所在机器的时区与本服务
-- 不一定一致（实测远端 MySQL 是 UTC、应用是 +08:00），两边混用会让"按时间比大小"
-- 的查询静默查不到数据 —— 曾经因此让网关永远拉不到新作废的票。
CREATE TABLE IF NOT EXISTS revoked_token (
    id         BIGINT      NOT NULL AUTO_INCREMENT,
    jti        CHAR(36)    NOT NULL COMMENT 'JWT 的 jti',
    user_id    BIGINT      NOT NULL,
    expires_at DATETIME    NOT NULL COMMENT '原票过期时间，之后可清理',
    reason     VARCHAR(24) NOT NULL DEFAULT 'logout' COMMENT 'logout/disabled/permission-change',
    revoked_at DATETIME    NOT NULL COMMENT '作废时间（由应用写入）',
    PRIMARY KEY (id),
    UNIQUE KEY uk_jti (jti),
    KEY idx_expires (expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='访问票黑名单（只装提前作废的）';

-- 权限变更事件。JWT 里带 pv（= platform_user.permission_version，注意不是 user_platform），
-- 下游读到某人的 pv 比票里的新，就能把"用旧 pv 签出来的票"判成失效 ——
-- 这是"把人移出数据平台"能在秒级生效、而不是等一个 TTL 的关键。
-- 只记事件不记明细：下游只需要知道"这个人的版本号变了"。
-- 表按 changed_at 只留一天；下游每轮拉"每人当前最高版本"，不靠时间游标做增量。
CREATE TABLE IF NOT EXISTS permission_event (
    id         BIGINT   NOT NULL AUTO_INCREMENT,
    user_id    BIGINT   NOT NULL COMMENT 'platform_user.id',
    version    INT      NOT NULL COMMENT '变更后的 permission_version',
    changed_at DATETIME NOT NULL COMMENT '变更时间（由应用写入）',
    PRIMARY KEY (id),
    KEY idx_changed (changed_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='权限变更事件（供下游失效旧票）';
