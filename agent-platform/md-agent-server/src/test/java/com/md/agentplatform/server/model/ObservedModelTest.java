package com.md.agentplatform.server.model;

import io.agentscope.core.model.Model;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ObservedModelTest {

    @Test
    void carriesStableModelIdentityWithoutChangingModelBehavior() {
        Model delegate = mock(Model.class);
        when(delegate.getModelName()).thenReturn("provider-model");
        when(delegate.getContextWindowSize()).thenReturn(131_072);

        ObservedModel model = new ObservedModel(delegate, "model-key", "provider", "provider-model");

        assertThat(model.modelKey()).isEqualTo("model-key");
        assertThat(model.provider()).isEqualTo("provider");
        assertThat(model.modelName()).isEqualTo("provider-model");
        assertThat(model.getModelName()).isEqualTo("provider-model");
        assertThat(model.getContextWindowSize()).isEqualTo(131_072);
    }
}
