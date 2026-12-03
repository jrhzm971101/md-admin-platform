package com.md.dataplatform.server.service.impl;

import com.md.dataplatform.model.metric.MetricDef;
import com.md.dataplatform.server.repository.IndicatorRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * 指标字典的<b>写事务边界</b>。
 *
 * <p>为什么单独一个类，而不是直接在 {@link IndicatorServiceImpl} 上打 {@code @Transactional}：
 * Spring 在进入被代理的方法**之前**就开启事务，也就是先要一条数据库连接。于是
 * 「请求参数非法」这种根本不需要数据库的坏事，会先撞上连接池 —— MySQL 不可用时
 * 400 变成 500，排查时看到的是「数据库连不上」，而真正的原因是类型写错了。
 *
 * <p>所以顺序必须是：<b>先校验（纯内存）→ 再开事务 → 只做写</b>。
 * 另外 {@code @Transactional} 不能自调用（走不到代理），必须由外部 bean 调用，
 * 这也是它必须独立成类而不能是 {@code IndicatorServiceImpl} 里的一个方法的原因。
 */
@Service
public class IndicatorWriteService {

    private final IndicatorRepository indicatorRepository;

    public IndicatorWriteService(IndicatorRepository indicatorRepository) {
        this.indicatorRepository = indicatorRepository;
    }

    /** 新增指标及其标签、自动血缘。三步要么全成，要么全不成 —— 半条指标比没有更难查。 */
    @Transactional
    public long insertWithMetadata(MetricDef row, List<String> tags) {
        long id = indicatorRepository.insert(row);
        indicatorRepository.replaceTags(id, tags);
        indicatorRepository.replaceAutoLineage(id, row.getSrcTable());
        return id;
    }

    /**
     * 更新指标及其标签；{@code refreshLineage} 为真时一并重建「上游=宽表」那行自动血缘
     * （宽表没变就不动，避免把人工登记的 ODS 节点连带重建）。
     */
    @Transactional
    public void updateWithMetadata(MetricDef row, List<String> tags, boolean refreshLineage) {
        indicatorRepository.update(row);
        indicatorRepository.replaceTags(row.getId(), tags);
        if (refreshLineage) {
            indicatorRepository.replaceAutoLineage(row.getId(), row.getSrcTable());
        }
    }

    /** 删除指标本体及其附属元数据（标签 / 血缘 / 自检日志）。 */
    @Transactional
    public void deleteWithMetadata(long metricId) {
        indicatorRepository.deleteById(metricId);
        indicatorRepository.deleteOwnMetadata(metricId);
    }
}
