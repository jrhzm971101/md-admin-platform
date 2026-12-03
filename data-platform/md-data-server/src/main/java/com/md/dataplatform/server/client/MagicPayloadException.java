package com.md.dataplatform.server.client;

/**
 * Magic API 返回体不符合预期结构时抛出。
 *
 * <p>刻意做成"必抛"而不是"返回空列表"：空列表和"上游确实没有新数据"无法区分，
 * 一旦把结构变更当成"没数据"，同步会安静地停止推进而没有任何告警 —— 这是同类系统最经典的静默故障。
 */
public class MagicPayloadException extends RuntimeException {

    public MagicPayloadException(String message) {
        super(message);
    }
}
