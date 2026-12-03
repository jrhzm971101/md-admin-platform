package com.md.dataplatform.model.rsp;

import com.md.dataplatform.model.metric.CheckSource;

import java.time.LocalDateTime;

/**
 * 自检结论。
 *
 * <p>source 必须一起返回：只写 ok=false 而不说查了什么，会把「本地库没数据」
 * 和「远端连不上」混成同一件事，而这两者的处置人完全不同。
 *
 * @param ok     是否通过
 * @param note   结论说明；失败时写清卡在哪一步
 * @param source 本次检查覆盖的范围
 * @param at     检查时刻；尚无记录时为 null
 */
public record IndicatorCheckRsp(boolean ok, String note, CheckSource source, LocalDateTime at) {
}
