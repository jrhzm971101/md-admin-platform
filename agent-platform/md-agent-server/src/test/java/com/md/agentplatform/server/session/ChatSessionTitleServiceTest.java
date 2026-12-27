package com.md.agentplatform.server.session;

import com.md.agentplatform.server.model.DbModelFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class ChatSessionTitleServiceTest {

    private JdbcTemplate jdbc;
    private ChatSessionTitleService service;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:title-" + UUID.randomUUID().toString().replace("-", "")
                        + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "sa",
                "");
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("""
                CREATE TABLE md_chat_session_meta (
                  owner_id VARCHAR(255) NOT NULL,
                  session_id VARCHAR(255) NOT NULL,
                  title VARCHAR(120) NOT NULL,
                  title_source VARCHAR(16) NOT NULL,
                  title_status VARCHAR(16) NOT NULL,
                  created_at_ms BIGINT NOT NULL,
                  updated_at_ms BIGINT NOT NULL,
                  PRIMARY KEY (owner_id, session_id)
                )
                """);
        service = new ChatSessionTitleService(jdbc);
    }

    @Test
    void 首次输入先落新会话占位并只投递一次异步生成() {
        AsyncChatSessionTitleGenerator generator = mock(AsyncChatSessionTitleGenerator.class);
        ReflectionTestUtils.setField(service, "generator", generator);

        service.ensureAutoTitle("u1", "s1", "排查昨天 Pod 重启原因");
        service.ensureAutoTitle("u1", "s1", "第二次请求不能再次命名");

        verify(generator).generate("u1", "s1", "排查昨天 Pod 重启原因");
        assertEquals("新会话", service.findTitle("u1", "s1"));
        Map<String, Object> row = jdbc.queryForMap(
                "SELECT title_source, title_status FROM md_chat_session_meta");
        assertEquals(ChatSessionTitleService.SOURCE_AUTO, row.get("title_source"));
        assertEquals(ChatSessionTitleService.STATUS_PENDING, row.get("title_status"));
    }

    @Test
    void 异步标题只更新仍处于AUTO_PENDING的记录() {
        service.ensureAutoTitle("u1", "s1", "分析 K8s 日志");
        AsyncChatSessionTitleGenerator generator = new AsyncChatSessionTitleGenerator(
                jdbc, mock(DbModelFactory.class), Runnable::run, "");

        assertEquals(1, generator.updateIfPending(
                "u1", "s1", "K8s 日志分析", ChatSessionTitleService.STATUS_READY));
        assertEquals("K8s 日志分析", service.findTitle("u1", "s1"));

        service.ensureAutoTitle("u2", "s2", "分析发布失败");
        assertEquals("发布失败排查", service.rename("u2", "s2", "发布失败排查"));
        assertEquals(0, generator.updateIfPending(
                "u2", "s2", "模型慢返回的旧标题", ChatSessionTitleService.STATUS_READY));
        assertEquals("发布失败排查", service.findTitle("u2", "s2"));
    }

    @Test
    void 用户标题会去掉控制字符并限制长度() {
        assertEquals("发布 问题 排查", service.rename("u", "s", "  发布\n问题\t排查  "));
        assertThrows(IllegalArgumentException.class, () -> service.rename("u", "s", "   "));
    }

    @Test
    void 模型标题清理引号前缀并限制长度() {
        assertEquals("Pod 重启原因排查", AsyncChatSessionTitleGenerator.sanitize(
                "标题：\"Pod 重启原因排查\"。"));
        assertThrows(IllegalArgumentException.class,
                () -> AsyncChatSessionTitleGenerator.sanitize("新会话"));
        String longTitle = AsyncChatSessionTitleGenerator.sanitize("一".repeat(40));
        assertEquals(28, longTitle.codePointCount(0, longTitle.length()));
        assertEquals("简短问候", AsyncChatSessionTitleGenerator.fallbackTitle("你好！"));
        assertEquals("排查 Pod 重启原因", AsyncChatSessionTitleGenerator.fallbackTitle(
                " 排查\nPod 重启原因。 "));
    }

    @Test
    void 重建标题保留人工标题并重置自动标题() {
        AsyncChatSessionTitleGenerator generator = mock(AsyncChatSessionTitleGenerator.class);
        ReflectionTestUtils.setField(service, "generator", generator);

        service.rename("u1", "manual", "跑批二阶段开发");
        assertEquals(false, service.regenerateAuto("u1", "manual", "不应覆盖人工标题"));

        service.ensureAutoTitle("u1", "auto", "排查发布失败");
        assertEquals(true, service.regenerateAuto("u1", "auto", "重新分析发布失败原因"));
        verify(generator).generate("u1", "auto", "重新分析发布失败原因");
        assertEquals(false, ChatSessionTitleService.isMeaningfulTitle(
                new ChatSessionTitleService.Meta("新会话", "AUTO", "READY")));
        assertEquals(false, ChatSessionTitleService.isMeaningfulTitle(
                new ChatSessionTitleService.Meta("喀麦隆", "AUTO", "READY")));
        assertEquals(true, ChatSessionTitleService.isMeaningfulTitle(
                new ChatSessionTitleService.Meta("排查 RabbitMQ 集群差异", "AUTO", "READY")));
    }

    @Test
    void 批量查询按用户与会话精确定位() {
        service.rename("u1", "s1", "日志排查");
        service.rename("u1", "s2", "发布失败");
        Map<String, String> titles = service.findTitles(List.of(
                new ChatSessionTitleService.Key("u1", "s1"),
                new ChatSessionTitleService.Key("u1", "s2")));

        assertEquals("日志排查", titles.get(ChatSessionTitleService.mapKey("u1", "s1")));
        assertEquals("发布失败", titles.get(ChatSessionTitleService.mapKey("u1", "s2")));
    }
}
