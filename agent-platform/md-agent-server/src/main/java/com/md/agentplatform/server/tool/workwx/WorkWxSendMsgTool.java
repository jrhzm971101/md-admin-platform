package com.md.agentplatform.server.tool.workwx;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.md.agentplatform.server.agent.PlatformTool;
import com.md.agentplatform.server.channel.AgentChannelView;
import com.md.agentplatform.server.channel.ChannelRuntime;
import com.md.agentplatform.server.channel.ChannelSendResult;
import com.md.agentplatform.server.channel.OutboundMessage;
import com.md.agentplatform.server.util.JsonUtil;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

/**
 * 企业微信智能机器人渠道查询与主动推送工具。
 *
 * <p>发送按 {@code md_channel.channel_id} 走统一的 ChannelRuntime，不再对外暴露松散的 botName；
 * 渠道是否存在、启用、在线以及是否支持主动发送都由 ChannelRuntime 统一校验。
 * 智能机器人通道不支持 @ 成员；需要 @ 人请使用 {@link WorkWxWebhookSendTool}。
 */
@Component
@PlatformTool
public class WorkWxSendMsgTool {

    private static final Logger logger = LoggerFactory.getLogger(WorkWxSendMsgTool.class);
    private static final String WECOM_BOT_TYPE = "wecom-bot";
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter TIME_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final ChannelRuntime channelRuntime;

    /**
     * ChannelRuntime 构造期会间接装配 AgentGatewayRuntime，而 AgentManager 扫描工具 Bean 时又会
     * 创建本类；这里延迟解析运行时，避免工具发现阶段形成启动循环依赖。
     */
    public WorkWxSendMsgTool(@Lazy ChannelRuntime channelRuntime) {
        this.channelRuntime = channelRuntime;
    }

    @Tool(
            name = "channel-list",
            description = """
                    查询当前可供 Agent 主动发送消息的渠道列表。

                    用途：
                    - 用户只描述机器人/助手名称或用途、没有提供 channelId 时，先调用本工具；
                    - 根据 displayName、description 选择最匹配的渠道，再把返回的 channelId 传给 workwx-send-msg；
                    - 多个渠道都可能匹配或无法确定时应向用户确认，不要猜测后直接发送。

                    参数：
                    - keyword：可选关键字，匹配渠道名称、下游描述、channelId 或渠道类型；
                    - channelType：可选渠道类型，如 wecom-bot；不确定时留空。

                    返回 JSON：success / count / channels / elapsedMs。
                    channels 中每项包含 channelId、displayName、description、channelType、typeLabel、
                    availability（ready / reconnecting）、supportedMsgTypes。
                    本工具只返回展示与发送所需的安全字段，不返回任何凭据。
                    """
    )
    public String listChannels(
            @ToolParam(name = "keyword", description = "可选关键字，匹配渠道名称、下游描述或 channelId") String keyword,
            @ToolParam(name = "channelType", description = "可选渠道类型过滤，如 wecom-bot；不确定时留空") String channelType
    ) {
        long startedAt = System.currentTimeMillis();
        ObjectNode result = JsonUtil.newObject();
        try {
            List<AgentChannelView> channels =
                    channelRuntime.listOutboundChannels(channelType, keyword);
            result.put("success", true);
            result.put("count", channels.size());
            ArrayNode items = result.putArray("channels");
            for (AgentChannelView channel : channels) {
                ObjectNode item = items.addObject();
                item.put("channelId", channel.channelId());
                item.put("displayName", channel.displayName());
                item.put("description", channel.description());
                item.put("channelType", channel.channelType());
                item.put("typeLabel", channel.typeLabel());
                item.put("availability", channel.availability());
                ArrayNode msgTypes = item.putArray("supportedMsgTypes");
                channel.supportedMsgTypes().forEach(msgTypes::add);
            }
            logger.info("[ChannelList] success=true count={} channelType={} keywordPresent={} elapsedMs={}",
                    channels.size(), trim(channelType), keyword != null && !keyword.isBlank(),
                    System.currentTimeMillis() - startedAt);
        } catch (RuntimeException error) {
            result.put("success", false);
            result.put("count", 0);
            result.put("error", "查询渠道列表失败: " + error.getMessage());
            logger.warn("[ChannelList] success=false channelType={} elapsedMs={}",
                    trim(channelType), System.currentTimeMillis() - startedAt, error);
        }
        result.put("elapsedMs", System.currentTimeMillis() - startedAt);
        return JsonUtil.stringify(result);
    }

    @Tool(
            name = "workwx-send-msg",
            description = """
                    企业微信智能机器人主动推送工具，通过指定 channelId 的 wecom-bot 渠道向单聊或群聊发送 markdown。

                    使用边界：
                    - 只能发给机器人与目标用户/群已有会话关系的单聊或群聊；
                    - 不支持 @ 成员；需要 @ 人请改用 workwx-webhook-send；
                    - channelId 对应渠道管理页面中的渠道 ID；省略且只有一个运行中的 wecom-bot
                      渠道时会自动使用该渠道。
                    - 不确定 channelId 或用户只说了机器人名称时，先调用 channel-list，根据
                      displayName / description 选择；存在歧义时向用户确认。

                    返回：JSON —— success / channelId / channelType / chatId / chatType / msgType /
                    errorCode / error / elapsedMs。失败时必须根据 success=false 与 error 处理，不能伪报成功。
                    """
    )
    public String sendMsg(
            @ToolParam(name = "text", description = "要发送的 markdown 消息内容") String text,
            @ToolParam(name = "chatid", description = "目标会话 ID；群聊填群 chatid，单聊填成员 userid") String chatid,
            @ToolParam(name = "chattype", description = "会话类型：group 或 single，默认 group") String chattype,
            @ToolParam(name = "channelId", description = "目标渠道 ID（md_channel.channel_id，例如 环境部署小助手，可通过 channel-list 查询）；只有一个运行中的 wecom-bot 渠道时可省略") String channelId
    ) {
        long startedAt = System.currentTimeMillis();
        String content = trim(text);
        String chatId = trim(chatid);
        String requestedChannel = trim(channelId);
        String normalizedChatType = normalizeChatType(chattype);
        if (content == null || content.isEmpty()) {
            return toJson(ChannelSendResult.failure(
                    requestedChannel, null, chatId, normalizedChatType,
                    OutboundMessage.MSG_TYPE_MARKDOWN, ChannelSendResult.ERROR_INVALID_ARGUMENT,
                    "text 不能为空", System.currentTimeMillis() - startedAt));
        }
        if (chatId == null || chatId.isEmpty()) {
            return toJson(ChannelSendResult.failure(
                    requestedChannel, null, chatId, normalizedChatType,
                    OutboundMessage.MSG_TYPE_MARKDOWN, ChannelSendResult.ERROR_INVALID_ARGUMENT,
                    "chatid 不能为空", System.currentTimeMillis() - startedAt));
        }
        if (normalizedChatType == null) {
            return toJson(ChannelSendResult.failure(
                    requestedChannel, null, chatId, trim(chattype),
                    OutboundMessage.MSG_TYPE_MARKDOWN, ChannelSendResult.ERROR_INVALID_ARGUMENT,
                    "chattype 只支持 group 或 single", System.currentTimeMillis() - startedAt));
        }

        String targetChannel = requestedChannel;
        if (targetChannel == null || targetChannel.isEmpty()) {
            List<String> live = channelRuntime.liveChannelIds(WECOM_BOT_TYPE);
            if (live.size() == 1) {
                targetChannel = live.get(0);
            } else {
                String message = live.isEmpty()
                        ? "未指定 channelId，且当前没有运行中的 wecom-bot 渠道"
                        : "未指定 channelId，当前有多个运行中的 wecom-bot 渠道: "
                                + String.join(", ", live);
                return toJson(ChannelSendResult.failure(
                        targetChannel, null, chatId, normalizedChatType,
                        OutboundMessage.MSG_TYPE_MARKDOWN,
                        live.isEmpty()
                                ? ChannelSendResult.ERROR_CHANNEL_NOT_RUNNING
                                : ChannelSendResult.ERROR_INVALID_ARGUMENT,
                        message, System.currentTimeMillis() - startedAt));
            }
        }

        String markdown = buildMarkdownContent(content);
        ChannelSendResult result;
        try {
            result = channelRuntime.sendMessage(
                    targetChannel,
                    new OutboundMessage(
                            chatId, normalizedChatType, OutboundMessage.MSG_TYPE_MARKDOWN, markdown));
        } catch (RuntimeException error) {
            result = ChannelSendResult.failure(
                    targetChannel, WECOM_BOT_TYPE, chatId, normalizedChatType,
                    OutboundMessage.MSG_TYPE_MARKDOWN, ChannelSendResult.ERROR_SEND_FAILED,
                    "发送调用异常: " + error.getMessage(),
                    System.currentTimeMillis() - startedAt);
        }
        logger.info("[WorkWxSend] success={} channel={} chatId={} chatType={} elapsedMs={} errorCode={}",
                result.success(), result.channelId(), chatId, normalizedChatType,
                result.elapsedMs(), result.errorCode());
        return toJson(result);
    }

    private static String buildMarkdownContent(String text) {
        String now = LocalDateTime.now(ZONE).format(TIME_FORMAT);
        return "**生成时间**：" + now + "\n\n"
                + text + "\n\n"
                + "> 🤖 本消息由智能助手自动生成";
    }

    private static String toJson(ChannelSendResult result) {
        ObjectNode node = JsonUtil.newObject();
        node.put("success", result.success());
        if (result.channelId() != null) {
            node.put("channelId", result.channelId());
        }
        if (result.channelType() != null) {
            node.put("channelType", result.channelType());
        }
        if (result.chatId() != null) {
            node.put("chatId", result.chatId());
        }
        if (result.chatType() != null) {
            node.put("chatType", result.chatType());
        }
        if (result.msgType() != null) {
            node.put("msgType", result.msgType());
        }
        if (result.errorCode() != null) {
            node.put("errorCode", result.errorCode());
        }
        if (result.errorMessage() != null && !result.errorMessage().isBlank()) {
            node.put("error", result.errorMessage());
        }
        node.put("elapsedMs", result.elapsedMs());
        return JsonUtil.stringify(node);
    }

    private static String normalizeChatType(String raw) {
        if (raw == null || raw.isBlank()) {
            return "group";
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "group", "group_chat", "群聊" -> "group";
            case "single", "single_chat", "私聊", "单聊", "user" -> "single";
            default -> null;
        };
    }

    private static String trim(String value) {
        return value == null ? null : value.trim();
    }
}
