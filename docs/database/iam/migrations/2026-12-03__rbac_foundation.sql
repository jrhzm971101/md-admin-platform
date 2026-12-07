-- RBAC foundation for an existing md_iam database.

ALTER TABLE iam_role
    ADD COLUMN description VARCHAR(255) DEFAULT NULL,
    ADD COLUMN built_in TINYINT NOT NULL DEFAULT 0,
    ADD COLUMN updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
        ON UPDATE CURRENT_TIMESTAMP;

ALTER TABLE iam_permission
    ADD COLUMN status TINYINT NOT NULL DEFAULT 1,
    ADD COLUMN built_in TINYINT NOT NULL DEFAULT 0,
    ADD COLUMN updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
        ON UPDATE CURRENT_TIMESTAMP;

ALTER TABLE user_role
    ADD COLUMN created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP;

ALTER TABLE role_permission
    ADD COLUMN created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP;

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
       AND p.code IN ('agent:use', 'agent:manage', 'tool_group:manage', 'permission_rule:manage'))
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

-- Preserve existing single-role membership as the initial multi-role assignment.
INSERT IGNORE INTO user_role (user_id, role_id)
SELECT up.user_id, r.id
FROM user_platform up
JOIN iam_role r
  ON r.platform = up.platform
 AND r.code = CASE
      WHEN up.platform = 'agent' AND up.role = 'ADMIN' THEN 'AGENT_ADMIN'
      WHEN up.platform = 'agent' THEN 'AGENT_USER'
      WHEN up.platform = 'data' AND up.role = 'ADMIN' THEN 'DATA_ADMIN'
      WHEN up.platform = 'data' THEN 'DATA_VIEWER'
      WHEN up.platform = 'personnel' AND up.role = 'ADMIN' THEN 'PERSONNEL_ADMIN'
      WHEN up.platform = 'personnel' THEN 'PERSONNEL_USER'
      ELSE NULL
    END;
