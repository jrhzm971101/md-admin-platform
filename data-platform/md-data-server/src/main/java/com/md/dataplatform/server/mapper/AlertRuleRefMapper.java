package com.md.dataplatform.server.mapper;

import com.md.dataplatform.server.repository.MetricRuleRef;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.Collection;
import java.util.List;

/**
 * 指标被哪些启用中的规则引用（{@code alert_rule_condition} ⋈ {@code alert_rule}）。
 *
 * <p>为什么不放在 {@code IndicatorRepository} 里写：这两张表是告警规则模块的地盘，
 * 规则模块落地后很可能整体替换掉它们（见 docs/data/db/md_data.sql 第九节的边界声明）。
 * 把 SQL 单独关在一个 mapper 里，替换时只需要改这一个文件。
 *
 * <p>停用的规则不算引用：它不参与评估，指标消失也不会让它算错数。
 *
 * <p>返回类型是不可变 record，所以用 {@link ConstructorArgs} 显式声明列到构造参数的对应
 * （同 {@link MetricFactMapper}）：不依赖「按名字自动装配构造参数」那个开关 ——
 * 它一旦被改，错的是字段顺序而不是报错。
 */
public interface AlertRuleRefMapper {

    @Select("""
            <script>
            SELECT c.metric_id AS metric_id, r.id AS rule_id
            FROM alert_rule_condition c
            JOIN alert_rule r ON r.id = c.rule_id
            WHERE r.enabled = 1
              AND c.metric_id IN
              <foreach collection="metricIds" item="metricId" open="(" separator="," close=")">
                  #{metricId}
              </foreach>
            ORDER BY c.metric_id, r.id
            </script>
            """)
    @ConstructorArgs({
            @Arg(column = "metric_id", javaType = Long.class),
            @Arg(column = "rule_id", javaType = Long.class)
    })
    List<MetricRuleRef> findEnabledRefs(@Param("metricIds") Collection<Long> metricIds);
}
