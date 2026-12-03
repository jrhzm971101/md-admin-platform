package com.md.dataplatform.server.controller;

import com.md.admin.security.webflux.web.CurrentUser;
import com.md.admin.security.webflux.web.CurrentUserView;
import com.md.dataplatform.model.req.IndicatorSaveReq;
import com.md.dataplatform.model.rsp.IndicatorCheckRsp;
import com.md.dataplatform.model.rsp.IndicatorDetailRsp;
import com.md.dataplatform.model.rsp.IndicatorRsp;
import com.md.dataplatform.server.service.IndicatorService;
import com.md.dataplatform.server.util.ProjectScope;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * 指标字典库接口。
 *
 * <p><b>为什么是两个前缀（{@code /api/indicators} 与 {@code /data/indicators}）</b>：
 * 前端 md-data-hub 的 api/indicators.ts 写死了 {@code /api/indicators}，而网关
 * {@code /data/**} 才会路由到本平台。两者都保留，谁也不用改代码去迁就对方：
 * 网关侧为 {@code /api/indicators/**} 单独加了一条路由（见 GatewayRoutesConfig），
 * {@code /data/indicators} 则是直连服务与运维脚本用的路径。
 *
 * <p><b>返回体不加 {@code R} 包装</b>：前端 {@code apiJson<T>} 直接反序列化成
 * {@code IndicatorSummary[]} / {@code IndicatorDetail}，再包一层它们就全变成 undefined 了
 * （agent-platform 的 AgentController 也是同样的裸 JSON 风格）。错误则统一走
 * {@code DataPlatformExceptionHandler}，返回带 message 字段的 {@code ApiErrorRsp} —— 前端
 * readApiError 认这个字段。
 *
 * <p><b>站点（X-Project）</b>：三个来源（请求头 / 查询参数 / 请求体）必须一致，
 * 不一致直接 400，不做「以谁为准」的猜测，见 {@link ProjectScope}。
 */
@RestController
@RequestMapping({"/api/indicators", "/data/indicators"})
public class IndicatorController {

    private final IndicatorService indicatorService;

    public IndicatorController(IndicatorService indicatorService) {
        this.indicatorService = indicatorService;
    }

    /** 指标列表，按站点过滤。 */
    @GetMapping
    public Mono<List<IndicatorRsp>> list(
            @RequestParam(required = false) String project,
            @RequestHeader(name = "X-Project", required = false) String headerProject) {
        return blocking(() -> indicatorService.list(ProjectScope.resolve(project, headerProject)));
    }

    /** 指标详情：口径、血缘、近 7 天走势、最近自检。 */
    @GetMapping("/{id}")
    public Mono<IndicatorDetailRsp> detail(
            @PathVariable long id,
            @RequestHeader(name = "X-Project", required = false) String headerProject) {
        return blocking(() -> indicatorService.detail(id, ProjectScope.resolve(null, headerProject)));
    }

    /** 新增指标。落库即草稿 + 暂停。 */
    @PostMapping
    public Mono<IndicatorRsp> create(
            @RequestBody IndicatorSaveReq req,
            @RequestHeader(name = "X-Project", required = false) String headerProject) {
        return blocking(() -> indicatorService.create(req, headerProject));
    }

    /** 编辑指标。被启用规则引用时，改口径字段会被拒绝（409）。 */
    @PutMapping("/{id}")
    public Mono<IndicatorRsp> update(
            @PathVariable long id,
            @RequestBody IndicatorSaveReq req,
            @RequestHeader(name = "X-Project", required = false) String headerProject) {
        return blocking(() -> indicatorService.update(id, req, headerProject));
    }

    /**
     * 删除指标。
     *
     * <p>返回体不能是空的：前端 {@code deleteIndicator} 走的是 {@code apiJson}，
     * 它一定会 {@code response.json()}，204 或空体会让删除在「后端已经删成功」之后抛异常。
     */
    @DeleteMapping("/{id}")
    public Mono<Map<String, Object>> delete(
            @PathVariable long id,
            @RequestHeader(name = "X-Project", required = false) String headerProject) {
        return blocking(() -> {
            indicatorService.delete(id, ProjectScope.resolve(null, headerProject));
            return Map.of("id", id, "deleted", true);
        });
    }

    /** 立即自检并返回结论（同时落一条自检日志）。 */
    @PostMapping("/{id}/check")
    public Mono<IndicatorCheckRsp> check(
            @PathVariable long id,
            @RequestHeader(name = "X-Project", required = false) String headerProject,
            @CurrentUser CurrentUserView user) {
        return blocking(() -> indicatorService.check(
                id, ProjectScope.resolve(null, headerProject),
                user == null ? null : user.username()));
    }

    private static <T> Mono<T> blocking(Supplier<T> work) {
        return Mono.fromCallable(work::get).subscribeOn(Schedulers.boundedElastic());
    }
}
