package com.md.agentplatform.server.artifact;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 清理到期文件、上传中断预留和上次删除失败的对象。
 *
 * <p>对象删除在数据库事务之外，所以这里采用“先提交 DELETING/释放额度，再删对象，
 * 最后记 DELETED”的状态机。重复执行只会重复删除同一个幂等对象，不会重复扣减额度。
 */
@Component
@ConditionalOnProperty(
        prefix = "agent-platform.sandbox",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true)
@ConditionalOnProperty(
        prefix = "agent-platform.artifacts",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true)
public class ArtifactCleanupJob {

    private static final Logger log = LoggerFactory.getLogger(ArtifactCleanupJob.class);
    private static final long STALE_UPLOAD_MS = 15L * 60 * 1000;

    private final ArtifactRepository repository;
    private final ArtifactObjectStore objects;

    public ArtifactCleanupJob(ArtifactRepository repository, ArtifactObjectStore objects) {
        this.repository = repository;
        this.objects = objects;
    }

    @Scheduled(cron = "0 35 3 * * *", zone = "Asia/Shanghai")
    public void cleanup() {
        long now = System.currentTimeMillis();
        List<ArtifactRecord> candidates =
                repository.findCleanupCandidates(now, now - STALE_UPLOAD_MS, 200);
        int deleted = 0;
        for (ArtifactRecord candidate : candidates) {
            try {
                ArtifactRecord claimed = repository.claimDeletion(candidate.artifactId(), now);
                if (claimed == null) {
                    continue;
                }
                objects.delete(claimed.storageKey());
                repository.markDeleted(claimed.artifactId(), System.currentTimeMillis());
                deleted += 1;
            } catch (RuntimeException error) {
                log.warn("[ArtifactCleanup] 删除失败 artifact={} err={}",
                        candidate.artifactId(), error.getClass().getSimpleName());
            }
        }
        if (deleted > 0) {
            log.info("[ArtifactCleanup] deleted={}", deleted);
        }
    }
}
