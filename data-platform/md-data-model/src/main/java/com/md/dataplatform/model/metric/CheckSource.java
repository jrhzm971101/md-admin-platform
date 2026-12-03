package com.md.dataplatform.model.metric;

/**
 * 自检来源（{@code metric_check_log.source}）。
 *
 * <p>必须记录来源，否则「自检通过」这句话没有信息量：
 * 只查了本地库就说「连通正常」，会让人误以为远端也通了。
 */
public enum CheckSource {

    /** 本地权威层就绪自检：查字典状态 + metric_fact 有无数据 + 数据新鲜度。不请求远端。 */
    LOCAL_CHAIN,

    /** 远端探活：经 Magic API 对区域 Doris 做最小查询。 */
    REMOTE_PROBE
}
