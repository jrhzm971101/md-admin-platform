package com.md.dataplatform.server.service;

import com.md.dataplatform.model.req.IndicatorSaveReq;
import com.md.dataplatform.model.rsp.IndicatorCheckRsp;
import com.md.dataplatform.model.rsp.IndicatorDetailRsp;
import com.md.dataplatform.model.rsp.IndicatorRsp;

import java.util.List;

/**
 * 指标字典（页面侧）业务接口。
 *
 * <p>所有方法都带站点参数，且**实现必须校验站点**：跨站点读写是本领域最严重的错误，
 * 一旦指标落到了别的站点，告警会拿另一个区域的阈值去评估，而两边都「看起来有数据」。
 */
public interface IndicatorService {

    /** 按站点列出指标。 */
    List<IndicatorRsp> list(String projectCode);

    /** 指标详情（含走势、血缘、最近自检）。 */
    IndicatorDetailRsp detail(long id, String projectCode);

    /** 新增指标。落库即草稿 + 暂停，审核发布后才允许被规则引用。 */
    IndicatorRsp create(IndicatorSaveReq req, String headerProject);

    /** 编辑指标。被启用规则引用时，不允许改会改变取值语义的字段。 */
    IndicatorRsp update(long id, IndicatorSaveReq req, String headerProject);

    /** 删除指标。被启用规则引用时拒绝删除。 */
    void delete(long id, String headerProject);

    /**
     * 自检并落一条自检日志。
     *
     * @param operator 触发人（JWT 登录名），可为 null
     */
    IndicatorCheckRsp check(long id, String headerProject, String operator);
}
