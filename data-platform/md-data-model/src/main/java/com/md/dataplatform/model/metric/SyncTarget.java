package com.md.dataplatform.model.metric;

import com.baomidou.mybatisplus.annotation.EnumValue;

/**
 * 同步链路标识，对应 {@code metric_sync_cursor.target_code}。
 *
 * <p>两条链路的游标各自独立推进：链路①卡住不应该阻塞链路②，
 * 否则一次远端故障会让报表层连带停更。
 *
 * <p>落库的值是 {@code code}，**不是枚举名**（库里存 MYSQL / ES，不是 DORIS_TO_MYSQL）。
 * 枚举名只用来在 Java 里区分两条链路，因此这里必须标 {@link EnumValue}：
 * 标了之后 MyBatis-Plus 的枚举处理器会按 {@code code} 读写，
 * 否则它会拿枚举名去 {@code valueOf}，读一行游标就抛 {@code IllegalArgumentException}。
 * 其余枚举（Grain / CheckSource …）的库里取值恰好等于枚举名，不需要这一层。
 */
public enum SyncTarget {

    /** 链路①：区域 Doris → 本地 MySQL（魔方 API 拉取）。 */
    DORIS_TO_MYSQL("MYSQL"),

    /** 链路②：本地 MySQL → 本地 ES（报表派生层）。 */
    MYSQL_TO_ES("ES");

    @EnumValue
    private final String code;

    SyncTarget(String code) {
        this.code = code;
    }

    /** 落库用的编码。 */
    public String code() {
        return code;
    }
}
