package com.md.agentplatform.model.alert.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** OpenObserve 告警回调请求。 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record OpenObserveAlertPayload(String msgtype, Text text) {
}
