package com.md.agentplatform.server.analytics.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;

/** 模型配额组、价格与告警阈值。 */
@Getter
@Setter
@TableName("md_model_quota")
public class ModelQuotaEntity {

    @TableId(value = "model_key", type = IdType.INPUT)
    private String modelKey;

    private String quotaGroup;
    private Long rpmLimit;
    private Long tpmLimit;
    private BigDecimal inputPricePerMillion;
    private BigDecimal outputPricePerMillion;
    private BigDecimal cachedInputPricePerMillion;
    private String currency;
    private Integer warningPercent;
    private Boolean enabled;
    private String updatedBy;
    private long updatedAtMs;
}
