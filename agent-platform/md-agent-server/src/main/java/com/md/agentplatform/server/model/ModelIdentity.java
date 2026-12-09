package com.md.agentplatform.server.model;

/** 运行时模型的可观测身份，避免统计时通过 modelName 猜 model_key。 */
public interface ModelIdentity {

    String modelKey();

    String provider();

    String modelName();
}
