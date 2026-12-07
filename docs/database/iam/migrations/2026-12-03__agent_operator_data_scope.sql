-- Agent 管理者可以查看平台成员并维护本地数据角色；资源范围仍由数据角色决定。
INSERT IGNORE INTO role_permission (role_id, permission_id)
SELECT r.id, p.id
FROM iam_role r
JOIN iam_permission p ON p.platform = r.platform
WHERE r.platform = 'agent'
  AND r.code = 'AGENT_OPERATOR'
  AND p.code IN ('access:member:read', 'access:resource_grant:manage');
