package com.md.dataplatform.server.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.md.dataplatform.model.metric.MetricDef;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 指标字典表的 Mapper（{@code metric_def}）。
 *
 * <p>本表是唯一「单列自增主键 + 常规增删改查」的表，因此直接继承
 * {@link BaseMapper}：按主键查、按主键改、按主键删，以及 {@code LambdaQueryWrapper}
 * 的条件查询全部由 MyBatis-Plus 生成，没有手写 SQL。
 *
 * <p>其余表的 mapper 不继承 BaseMapper，理由见各自类注释 —— 复合主键、upsert、
 * 聚合查询这三类场景下，{@code BaseMapper} 提供的方法要么不适用、要么语义不明确。
 */
public interface MetricDefMapper extends BaseMapper<MetricDef> {

    /**
     * 载入某站点的指标字典，供同步链路把 E 组冗余列（名称/领域/值形态/聚合语义/单位/小数位）
     * 展开进事实表。
     *
     * <p>刻意只取这几列而不是整行：这条查询每次同步都要跑，而同步只关心这几列；
     * 与页面侧 {@link #selectList} 那种「读全列、少一列就会写坏」的诉求刚好相反，
     * 两者的取舍写在这里，免得以后有人把它们「统一」成一条 SQL。
     */
    @Select("""
            SELECT metric_code, metric_name, domain_code, value_type, agg_type, unit, scale
            FROM metric_def
            WHERE project_code = #{projectCode}
            """)
    List<MetricDef> selectDict(@Param("projectCode") String projectCode);
}
