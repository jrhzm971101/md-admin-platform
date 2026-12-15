# Agent 聊天多模态输入

日期：2026-12-14

## 范围

聊天消息支持：

- 文本；
- 多张图片；
- 多个文档；
- 文本、图片、文档混合发送；
- 纯附件消息，不要求额外文本。

语音消息本期不实现。

## 请求协议

原有 `message` 字段继续承载文本。新增 `parts` 数组承载附件：

```json
{
  "message": "请对比这两张截图和文档",
  "parts": [
    {
      "id": "image-1",
      "type": "IMAGE",
      "name": "before.png",
      "mimeType": "image/png",
      "sizeBytes": 12345,
      "data": "BASE64"
    },
    {
      "id": "doc-1",
      "type": "DOCUMENT",
      "name": "requirements.pdf",
      "mimeType": "application/pdf",
      "sizeBytes": 23456,
      "data": "BASE64"
    }
  ],
  "sessionId": "...",
  "userId": "..."
}
```

纯文本客户端不需要传 `parts`，旧请求保持兼容。

## AgentScope 映射

- `message` 和非空 `TEXT` part → `TextBlock`
- `IMAGE` → `ImageBlock + Base64Source`
- `DOCUMENT` → `DocumentBlock + Base64Source`

文本、图片和文档按请求顺序进入同一个 USER `Msg`。

## 支持格式与限制

图片：

- PNG、JPEG、GIF、WebP；
- 单张最大 10MB。

文档：

- PDF、Word、Excel、PowerPoint；
- TXT、Markdown、CSV、JSON、YAML；
- 单个最大 20MB。

单条消息最多 8 个 part，附件总原始大小最大 30MB。WebFlux 请求体上限提高到 50MB，用于容纳 Base64 编码开销。

## 主要实现

- `ChatContentPart`
- `ChatContentAssembler`
- `ChatStreamService.chatContent`
- `AgentChatController`

校验失败返回 HTTP 400，并在 `error` 字段中给出具体原因。

## 测试

- 文本 + 多图片 + 多文档混合组装；
- 纯图片附件；
- 不支持的语音类型被明确拒绝；
- 原有纯文本聊天链路继续通过。
