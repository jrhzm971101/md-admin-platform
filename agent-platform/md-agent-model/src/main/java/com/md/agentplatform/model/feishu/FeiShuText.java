package com.md.agentplatform.model.feishu;

import com.md.agentplatform.model.alert.request.Text;

import lombok.Data;

@Data
public class FeiShuText {
    String text;

    public FeiShuText(String text) {
        this.text = text;
    }
}
