package com.md.dataplatform.model.req;

import java.io.Serializable;
import java.util.List;

/**
 * 指标新增/编辑请求，字段与前端 IndicatorInput 一一对应。
 *
 * <p>全部用 String 接收、由服务层显式解析成枚举：解析失败时能返回
 * 「非法类型: XXX（期望 NUMERIC/STATE/STATISTICAL）」这种能自助修的错误，
 * 交给 Jackson 反序列化只会得到一句 400，还说不清是哪个字段。
 *
 * @param name        指标中文名
 * @param desc        业务口径说明
 * @param type        页面分类 NUMERIC/STATE/STATISTICAL
 * @param granularity 粒度 REALTIME/HOURLY/DAILY
 * @param project     站点。与请求头 X-Project 不一致时直接拒绝，见 IndicatorService
 * @param table       数仓宽表/视图名
 * @param sql         口径 SQL 在数仓仓库的路径（指标编码由它的文件名推导）
 * @param unit        单位，状态型留空
 * @param owner       归口团队
 * @param tags        标签，可为空
 */
public record IndicatorSaveReq(String name,
                               String desc,
                               String type,
                               String granularity,
                               String project,
                               String table,
                               String sql,
                               String unit,
                               String owner,
                               List<String> tags) implements Serializable {
}
