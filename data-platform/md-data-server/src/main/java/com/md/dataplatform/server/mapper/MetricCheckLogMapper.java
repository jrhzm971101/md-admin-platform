package com.md.dataplatform.server.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.md.dataplatform.model.metric.MetricCheckLog;

/**
 * 指标自检日志的 Mapper（{@code metric_check_log}）。
 *
 * <p>只插不改：一次自检一行，页面取最新一行（按 {@code id} 倒序取一条），
 * 历史行保留下来就是「链路抖没抖」的证据。因此本 mapper 只需要 {@link BaseMapper}
 * 的插入、按条件查询与按条件删除，没有任何手写 SQL。
 */
public interface MetricCheckLogMapper extends BaseMapper<MetricCheckLog> {
}
