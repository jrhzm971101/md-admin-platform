package com.md.dataplatform.server.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.md.dataplatform.model.metric.MetricTag;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 指标标签的 Mapper（{@code metric_tag}）。
 *
 * <p>继承 {@link BaseMapper} 是为了白拿条件查询与按条件删除（按 {@code metric_id} 过滤），
 * 但**不要**用 {@code selectById} / {@code updateById}：本表是
 * {@code (metric_id, tag_name)} 复合主键，没有单列主键，那些方法在这里没有意义。
 *
 * <p>批量写用一条多值 INSERT，而不是循环单条插入：一次保存的标签是同一批语义，
 * 拆成 N 条语句只多了 N 次往返，没有任何好处。
 */
public interface MetricTagMapper extends BaseMapper<MetricTag> {

    /** 某个指标的标签，按字母序。 */
    @Select("SELECT tag_name FROM metric_tag WHERE metric_id = #{metricId} ORDER BY tag_name")
    List<String> findTagNames(@Param("metricId") long metricId);

    /** 批量插入标签。调用方保证标签已去重（主键会拒绝重复）。 */
    @Insert("""
            <script>
            INSERT INTO metric_tag (metric_id, tag_name) VALUES
            <foreach collection="tagNames" item="tagName" separator=",">
                (#{metricId}, #{tagName})
            </foreach>
            </script>
            """)
    int insertBatch(@Param("metricId") long metricId, @Param("tagNames") List<String> tagNames);
}
