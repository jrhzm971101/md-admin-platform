package com.md.agentplatform.model.state.response;

/**
 * 状态库批量扫描的投影：一条会话槽位出现在哪张状态表。
 *
 * <p>这是服务层内部归组用的查询结果，不直接作为接口响应；会话列表把同一
 * {@code slotId} 的多个 {@code tableName} 聚成数组后再返回页面。
 */
public class StateSlotTableRow {

    private String slotId;
    private String tableName;

    public String getSlotId() {
        return slotId;
    }

    public void setSlotId(String slotId) {
        this.slotId = slotId;
    }

    public String getTableName() {
        return tableName;
    }

    public void setTableName(String tableName) {
        this.tableName = tableName;
    }
}
