-- ============================================================
-- 迁移：platform.route_prefix 拆成 home_path + api_prefix
--
-- 背景：route_prefix 一列同时想表达两件事，而且值停在老前缀（/data/**、/agent/**）——
--   页面路径：门户卡片跳转目标，/data/（入口 nginx 托管 md-data-hub）
--   接口前缀：网关路由前缀，/data-platform/**（服务 context-path）
-- 两者混用会让"页面路径"被当成"要校验平台权限的接口"。这一列没有任何代码在读，
-- 但照着它配 nginx / 网关一定配错，所以拆开。
--
-- 执行方式（在 md_iam 库上）：
--   mysql -h<host> -P<port> -u<user> -p md_iam < 2026-09-23__platform_home_path_api_prefix.sql
-- 本脚本只跑一次；重复执行会在 ADD COLUMN / DROP COLUMN 上报 duplicate/unknown column，
-- 那是"已经迁过了"，忽略即可。
-- ============================================================

ALTER TABLE platform
    ADD COLUMN home_path  VARCHAR(64) NOT NULL DEFAULT '' COMMENT '门户跳转的页面路径：/data/' AFTER icon,
    ADD COLUMN api_prefix VARCHAR(64) NOT NULL DEFAULT '' COMMENT '网关路由前缀：/data-platform/**' AFTER home_path;

-- 编码即 JWT 的 platforms claim，也是网关 platform-prefixes 的值，不要改。
UPDATE platform SET home_path = '/admin/', api_prefix = '/admin-platform/**' WHERE code = 'admin';
UPDATE platform SET home_path = '/agent/', api_prefix = '/agent-platform/**' WHERE code = 'agent';
UPDATE platform SET home_path = '/data/',  api_prefix = '/data-platform/**'  WHERE code = 'data';

-- 去掉上面的默认值：新平台必须显式写清楚这两列，而不是继承一个可能是错的空串。
ALTER TABLE platform
    MODIFY COLUMN home_path  VARCHAR(64) NOT NULL COMMENT '门户跳转的页面路径：/data/',
    MODIFY COLUMN api_prefix VARCHAR(64) NOT NULL COMMENT '网关路由前缀：/data-platform/**';

ALTER TABLE platform DROP COLUMN route_prefix;

SELECT id, code, name, home_path, api_prefix, status, sort FROM platform ORDER BY sort;
