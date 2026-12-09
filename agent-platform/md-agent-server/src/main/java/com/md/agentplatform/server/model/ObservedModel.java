package com.md.agentplatform.server.model;

import io.agentscope.core.message.Msg;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ToolSchema;
import reactor.core.publisher.Flux;

import java.util.List;

/** 透明代理真实模型，只额外携带稳定的 model_key / provider。 */
final class ObservedModel implements Model, ModelIdentity {

    private final Model delegate;
    private final String modelKey;
    private final String provider;
    private final String modelName;

    ObservedModel(Model delegate, String modelKey, String provider, String modelName) {
        this.delegate = delegate;
        this.modelKey = modelKey;
        this.provider = provider;
        this.modelName = modelName == null || modelName.isBlank()
                ? delegate.getModelName() : modelName;
    }

    @Override
    public Flux<ChatResponse> stream(List<Msg> messages, List<ToolSchema> tools,
                                     GenerateOptions options) {
        return delegate.stream(messages, tools, options);
    }

    @Override
    public String getModelName() {
        return modelName;
    }

    @Override
    public String modelName() {
        return modelName;
    }

    @Override
    public boolean supportsNativeStructuredOutput() {
        return delegate.supportsNativeStructuredOutput();
    }

    @Override
    public boolean supportsNativeStructuredOutputWithTools() {
        return delegate.supportsNativeStructuredOutputWithTools();
    }

    @Override
    public int getContextWindowSize() {
        return delegate.getContextWindowSize();
    }

    @Override
    public String modelKey() {
        return modelKey;
    }

    @Override
    public String provider() {
        return provider;
    }
}
