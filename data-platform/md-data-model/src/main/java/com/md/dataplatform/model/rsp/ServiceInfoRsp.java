package com.md.dataplatform.model.rsp;

import com.fasterxml.jackson.annotation.JsonFormat;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 平台自检信息（供 {@code GET /data/ping} 返回）。
 *
 * @param name    平台展示名
 * @param schema  归属库名
 * @param profile 生效的 Spring profile
 * @param time    服务端时间
 */
public record ServiceInfoRsp(String name,
                            String schema,
                            String profile,
                            @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime time)
        implements Serializable {
}
