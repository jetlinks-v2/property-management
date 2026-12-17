package org.jetlinks.pro.property.base.space;

import reactor.core.publisher.Mono;

/** 空间首次成为项目时在同步事务内调用。实现仅初始化本模块数据，重复调用须保留已有配置。 */
public interface ProjectInitializer {
    Mono<Void> initializeProject(String projectId);
}
