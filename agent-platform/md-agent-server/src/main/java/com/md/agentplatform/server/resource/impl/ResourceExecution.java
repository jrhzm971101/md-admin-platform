package com.md.agentplatform.server.resource.impl;

import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.function.Supplier;

/** 资源用例统一把阻塞式 Store 调用切到弹性线程池。 */
final class ResourceExecution {

    private ResourceExecution() {
    }

    static <T> Mono<T> blocking(Supplier<T> work) {
        return Mono.fromCallable(work::get).subscribeOn(Schedulers.boundedElastic());
    }
}
