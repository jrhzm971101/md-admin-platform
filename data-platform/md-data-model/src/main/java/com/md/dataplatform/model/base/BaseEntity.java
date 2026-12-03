package com.md.dataplatform.model.base;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 持久化实体公共字段：主键 + 审计时间。
 *
 * <p>各业务表实体继承本类，字段名与 DDL 保持一致（见 ARCHITECTURE.md 的库表约定）。
 */
@Data
public class BaseEntity implements Serializable {

    /** 主键 ID。由数据库自增生成（各表 DDL 均为 AUTO_INCREMENT），插入时不赋值。 */
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /**
     * 创建时间。**任何更新都不许带这一列**：它就是「这行什么时候进来的」，
     * 让 UPDATE 把它写回旧值只会误导排查。
     */
    @TableField(updateStrategy = FieldStrategy.NEVER)
    private LocalDateTime createdAt;

    /**
     * 更新时间。**任何更新都不许带这一列**，理由不是美观，是会算错数：
     * 该列由 DDL 的 {@code ON UPDATE CURRENT_TIMESTAMP} 自动推进，而 MySQL 只在
     * 「这一行真的被改动」时才推进它 —— 这正是同步链路②按 {@code updated_at} 增量复制的前提。
     * 一旦 UPDATE 语句显式写了 {@code updated_at = <读出来的旧值>}，自动推进被跳过，
     * 复制游标就再也看不见这次改动：那一行会在报表里永远停在旧值上。
     */
    @TableField(updateStrategy = FieldStrategy.NEVER)
    private LocalDateTime updatedAt;
}
