package com.md.agentplatform.controller.workspace;

import com.md.agentplatform.server.workspace.WorkspaceConfigException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.List;
import java.util.Map;

/** 工作区配置仓库异常翻译。 */
@RestControllerAdvice
public class WorkspaceConfigExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(WorkspaceConfigExceptionHandler.class);

    @ExceptionHandler(WorkspaceConfigException.class)
    public ResponseEntity<Map<String, Object>> handle(WorkspaceConfigException e) {
        HttpStatus status = switch (e.kind()) {
            case INVALID -> HttpStatus.BAD_REQUEST;
            case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case CONFLICT -> HttpStatus.CONFLICT;
            case UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE;
        };
        if (status.is5xxServerError()) {
            log.error("[WorkspaceConfig] {}", e.getMessage(), e);
        } else {
            log.warn("[WorkspaceConfig] {} → {}", status.value(), e.getMessage());
        }
        return ResponseEntity.status(status).body(Map.of(
                "error", e.getMessage(),
                "kind", e.kind().name(),
                "violations", List.of(e.getMessage())));
    }
}
