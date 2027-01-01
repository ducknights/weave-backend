package com.weave.assistant.wiki;

import com.weave.assistant.config.AssistantWikiProperties;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 验证 {@link WikiStore} 能真正读出 weave-wiki 仓库的页面。
 * <p>
 * 目录用系统属性覆盖：{@code mvn test -Dwiki.path=D:/path/to/weave-wiki}；
 * 默认取 {@code D:/Graduation Design/weave-wiki}，目录不存在时跳过（CI 上没有这份仓库）。
 */
class WikiStoreTest {

    private static final String DEFAULT_WIKI = "D:/Graduation Design/weave-wiki";

    private WikiStore load() {
        String path = System.getProperty("wiki.path", DEFAULT_WIKI);
        Assumptions.assumeTrue(Files.isDirectory(Paths.get(path)), "跳过：知识库目录不存在 " + path);

        AssistantWikiProperties properties = new AssistantWikiProperties();
        properties.setPath(path);
        properties.setFailFast(true);

        WikiStore store = new WikiStore(properties);
        store.load();
        return store;
    }

    @Test
    void 能加载全部页面并算出版本哈希() {
        WikiStore store = load();
        WikiStore.Snapshot snapshot = store.snapshot();

        assertTrue(store.size() >= 17, "至少应有 17 页，实际 " + store.size());
        assertEquals(store.size(), snapshot.pageCount());
        assertEquals(64, snapshot.hash().length(), "快照哈希应是 SHA-256 十六进制");
        assertFalse(snapshot.byStatus().isEmpty());
        assertTrue(snapshot.byStatus().containsKey("stable"), "应存在 stable 页");

        System.out.printf("加载 %d 页，快照 %s，耗时 %d ms%n",
                snapshot.pageCount(), snapshot.shortHash(), snapshot.loadMillis());
        System.out.println("按状态：" + snapshot.byStatus());
        System.out.println("按类型：" + snapshot.byType());
    }

    @Test
    void 能解析出人工核定的页面() {
        WikiStore store = load();
        WikiPage page = store.byId("学籍/学分与绩点").orElse(null);

        assertNotNull(page, "应能按 id 找到《学分与绩点》");
        assertEquals("Reference", page.type());
        assertEquals("stable", page.status());
        assertEquals("human:ducknights", page.verifiedBy());
        assertFalse(page.sources().isEmpty(), "应解析出 sources");
        assertTrue(page.sources().get(0).resource().startsWith("/raw/StudentGuide2020.md#pdf="));
        assertTrue(page.body().contains("# 是什么"), "正文应包含三节结构");
    }

    @Test
    void 目录不存在时快速失败而不是静默启动() {
        AssistantWikiProperties properties = new AssistantWikiProperties();
        properties.setPath("D:/this/path/does/not/exist-" + System.nanoTime());
        properties.setFailFast(true);

        WikiStore store = new WikiStore(properties);
        try {
            store.load();
            throw new AssertionError("应当抛出 IllegalStateException");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("知识库目录不存在"));
        }
    }
}
