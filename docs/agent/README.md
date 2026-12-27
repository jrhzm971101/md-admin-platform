# Agent Platform

> Back to [Documentation](../README.md)

## Overview

- [Module README](../../agent-platform/README.md)
- [Architecture overview](../changelog/agent/2026-09-22_architecture-overview.md)
- [Platform maturity roadmap](../changelog/agent/2026-11-17_platform-maturity-roadmap.md)
- [Production readiness](agent-production-readiness.md)
- [Interview learning plan](2026-12-11_agent-interview-learning-plan.md)
- [Quick code review route](2026-12-11_agent-code-review-route.md)
- [Post-12.3 capability review and interview handbook](2026-12-12_agent-capability-review-and-interview-guide.md)
- [Engineering interview crash guide](2026-12-25_agent-platform-engineering-interview-crash-guide.md)
- [WebFlux project guide](2026-12-27_webflux-project-guide.md)
- [Timeline](TIMELINE.md)

## Control Plane

- [Control-plane metadata](../changelog/agent/2026-09-21_control-plane-metadata.md)
- [Channels and gateway](../changelog/agent/2026-09-22_channel-and-gateway-control-plane.md)
- [Models and overview](../changelog/agent/2026-09-23_control-plane-model-and-overview.md)
- [Environment catalog](../changelog/agent/2026-09-23_environment-catalog.md)
- [Environment instance selection](../changelog/agent/2026-12-25_environment-instance-selection.md)
- [Workflow design](../changelog/agent/2026-09-23_workflow-design.md)

## Security and Data Isolation

- [Agent user data isolation design](design/agent-user-data-isolation.md)

## Runtime and Reliability

- [Trace observability](../changelog/agent/2026-09-20_runtime-trace-observability.md)
- [Trace persistence and runId](../changelog/agent/2026-09-21_trace-persistence-and-runid.md)
- [Run coordination](../changelog/agent/2026-12-04_runtime-run-coordination-step2.md)
- [Cancellation](../changelog/agent/2026-12-04_runtime-cancellation-step3.md)
- [Confirmation persistence](../changelog/agent/2026-12-04_pending-confirmation-persistence-step4.md)
- [Scheduled runs](../changelog/agent/2026-12-07_agent-schedule-runtime.md)
- [Quality evaluation](evaluation-module.md)

## Conversation

- [Chat output artifacts design](design/chat-output-artifacts.md)
- [Chat progress and session-list presentation](design/chat-session-list-presentation.md)

## Context Management

- [Architecture and mechanism](../architecture/context-management.md)
- [Context/state/workspace model](../architecture/context-state-and-workspace.md)
- [REACT context guard](../changelog/agent/2026-12-04_react-context-guard-middleware.md)
- [Policy configuration](../changelog/agent/2026-12-04_context-policy-config-step2.md)
- [Effective policy resolution](../changelog/agent/2026-12-04_context-policy-effective-resolution-step3.md)
- [HARNESS policy](../changelog/agent/2026-12-04_harness-context-policy-step4.md)
- [Telemetry](../changelog/agent/2026-12-04_context-telemetry-step5.md)
- [Release and migration](../changelog/agent/2026-12-04_context-management-release-step6.md)
- [Acceptance cases](../changelog/agent/2026-12-05_context-management-acceptance-cases.md)

## Workspace and Sandbox

- [Workspace local filesystem](../changelog/agent/2026-12-08_workspace-local-filesystem.md)
- [Harness workspace migration (historical)](../changelog/agent/2026-09-23_harness-workspace-to-mysql.md)
- [Default sandbox persistence](../changelog/agent/2026-12-06_harness-default-sandbox-persistence.md)
- [Java 21 sandbox SOP](../changelog/agent/2026-12-05_agent-sandbox-java21-sop.md)
- [TOS workspace configuration](../changelog/agent/2026-12-06_tos-workspace-config-crud.md)

## Tools and Integrations

- [GitLab API tools](gitlab-api-tools.md)
- [GitLab workspace tools](gitlab-api-workspace-tools.md)
- [Pipeline image to code](gitlab-pipeline-image-to-code.md)
- [JGit capabilities](git-tools-jgit-capabilities.md)

## History and Analysis

- [Chronological changelog](../changelog/agent/README.md)
- [SkyWalking analysis](analysis/)
- [Archived migrations](archive/db-migrations/README.md)
- [Archived Nacos AI design](archive/nacos-ai-removal/)
