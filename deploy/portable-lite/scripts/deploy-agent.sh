#!/usr/bin/env bash
source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/lib.sh"
deploy_java_service md-agent-platform md-agent-platform.jar md-agent-platform.yaml
