-- Rename the administrative platform to personnel across routing and membership data.
-- This migration assumes the historical platform code is `admin`.

UPDATE platform
SET code = 'personnel',
    name = '人事平台',
    home_path = '/personnel/',
    api_prefix = '/personnel-platform/**',
    updated_at = CURRENT_TIMESTAMP
WHERE code = 'admin';

UPDATE user_platform
SET platform = 'personnel',
    updated_at = CURRENT_TIMESTAMP
WHERE platform = 'admin';

UPDATE iam_role
SET platform = 'personnel'
WHERE platform = 'admin';

UPDATE iam_permission
SET platform = 'personnel'
WHERE platform = 'admin';
