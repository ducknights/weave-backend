package com.weave.assistant.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 知识库（weave-wiki 仓库）相关配置，对应 application.yml 里的 {@code assistant.wiki.*}。
 */
@Data
@ConfigurationProperties(prefix = "assistant.wiki")
public class AssistantWikiProperties {

    /**
     * 快照目录。本地开发指向 weave-wiki 仓库；部署时指向容器内挂载的 /app/wiki。
     */
    private String path = "../deploy/data/weave-wiki";

    /**
     * 单次问答最多带入几页正文。
     */
    private int maxPages = 3;

    /**
     * 目录不存在时是否直接启动失败。
     * 保持 true：宁可起不来，也不要静默变成「没有知识」的服务。
     */
    private boolean failFast = true;
}
