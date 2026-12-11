package com.md.agentplatform.server.evaluation;

import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.util.concurrent.atomic.AtomicBoolean;

/** 评测表首次使用时幂等创建，兼容已有部署。 */
@Component
public class EvaluationSchemaStore {

    private final DataSource dataSource;
    private final AtomicBoolean ready = new AtomicBoolean(false);

    public EvaluationSchemaStore(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    public void ensureSchema() {
        if (ready.get()) {
            return;
        }
        synchronized (ready) {
            if (ready.get()) {
                return;
            }
            new ResourceDatabasePopulator(new ClassPathResource("db/eval-schema.sql"))
                    .execute(dataSource);
            ready.set(true);
        }
    }
}
