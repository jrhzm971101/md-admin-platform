# md-admin-platform Documentation

This directory is the only maintained documentation root for the repository.
Module-root `README.md` files describe local build/run boundaries; cross-cutting
design, operations, decisions, and implementation history belong here.

## Start Here

| Need | Entry |
| --- | --- |
| Understand the platform | [Architecture](architecture/platform.md) |
| Review authorization | [RBAC](security/rbac.md) |
| Work on Agent Platform | [Agent documentation](agent/README.md) |
| Work on Data Platform | [Data documentation](data/README.md) |
| Deploy and operate | [Operations](operations/README.md), [Deployment](deployment/README.md) |
| Find database changes | [Database](database/README.md) |
| Review implementation history | [Changelog](changelog/README.md) |
| Add or move documentation | [Documentation standard](contributing/documentation.md) |

## Structure

| Directory | Responsibility |
| --- | --- |
| `architecture/` | System boundaries and long-lived technical models |
| `security/` | Identity, RBAC, authorization, and audit models |
| `agent/` | Agent platform design, integrations, analysis, and archives |
| `data/` | Data platform contracts, dictionaries, DDL, and ES templates |
| `operations/` | Runtime operations, observability, and acceptance |
| `deployment/` | Deployment guides and historical manifests |
| `database/` | Current schemas and database migration guides |
| `changelog/` | Dated implementation records, separated by domain |
| `contributing/` | Documentation and engineering contribution rules |

## Source-of-Truth Rules

1. Put maintained documentation under `docs/`; do not create new `.docs`,
   module-level `docs`, or deployment-local document trees.
2. Keep each module-root `README.md` concise and focused on build/run/ownership.
3. Store dated implementation records chronologically under
   `docs/changelog/agent` or `docs/changelog/platform`.
4. Store historical material under `docs/agent/archive` or
   `docs/deployment/legacy-k8s`; mark it clearly as historical.
5. Never commit passwords, tokens, AccessKeys, private keys, or unredacted
   customer data. Use examples with `REPLACE_ME`.
6. When moving a document, update its index and verify all relative links in the
   same change.
