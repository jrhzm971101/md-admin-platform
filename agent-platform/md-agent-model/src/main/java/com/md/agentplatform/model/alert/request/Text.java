package com.md.agentplatform.model.alert.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** OpenObserve 文本消息体。 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record Text(String content) {
}
