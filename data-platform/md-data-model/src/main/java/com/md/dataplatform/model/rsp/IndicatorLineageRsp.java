package com.md.dataplatform.model.rsp;

import java.util.List;

/**
 * 指标血缘。
 *
 * <p>两个列表都只包含真实存在的节点，不做任何推导补全：血缘的价值在于「顺着它能找到人」，
 * 掺进一条猜出来的表名就会把排查带到错的方向。上游至少含该指标的宽表（机制保证），
 * 下游默认可能为空 —— 空表示「还没有登记消费方」，不是「没有消费方」。
 */
public record IndicatorLineageRsp(List<String> upstream, List<String> downstream) {
}