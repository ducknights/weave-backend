package com.weave.assistant.wiki;

import com.weave.assistant.config.AssistantWikiProperties;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

/**
 * 知识库只读快照。
 * <p>
 * 启动时把 {@code assistant.wiki.path} 下的 {@code pages/**}{@code /*.md} 全部读进内存
 * （当前 17 页，约 100 KB），并对「路径 + 内容」算一个 SHA-256 作为<b>快照版本</b>：
 * 页面一改哈希就变，答案缓存随之失效，日志里也能对上当时用的是哪版知识。
 * <p>
 * 运行期只读，不写回任何文件；wiki 的权威版本在 git 仓库里，不在这里。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WikiStore {

    private final AssistantWikiProperties properties;

    /** id -> 页面，按 id 排序保证快照哈希稳定 */
    private final Map<String, WikiPage> pages = new LinkedHashMap<>();

    private final AtomicReference<Snapshot> snapshot = new AtomicReference<>(Snapshot.empty());

    @PostConstruct
    public void load() {
        long start = System.currentTimeMillis();
        Path root = Paths.get(properties.getPath()).toAbsolutePath().normalize();
        Path pagesDir = root.resolve("pages");

        if (!Files.isDirectory(pagesDir)) {
            String message = "知识库目录不存在：" + pagesDir
                    + "（配置项 assistant.wiki.path = " + properties.getPath() + "）";
            if (properties.isFailFast()) {
                throw new IllegalStateException(message
                        + "。本地开发请把 path 指向 weave-wiki 仓库，或确认 deploy/data/weave-wiki 的目录联接已建立。");
            }
            log.warn("{}，服务将以空知识库启动", message);
            return;
        }

        List<Path> files;
        try (Stream<Path> stream = Files.walk(pagesDir)) {
            files = stream.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".md"))
                    .sorted()
                    .toList();
        } catch (IOException e) {
            throw new IllegalStateException("读取知识库目录失败：" + pagesDir, e);
        }

        Map<String, WikiPage> loaded = new TreeMap<>();
        List<String> invalid = new ArrayList<>();
        MessageDigest digest = sha256();

        for (Path file : files) {
            String relative = root.relativize(file).toString().replace('\\', '/');
            try {
                byte[] bytes = Files.readAllBytes(file);
                String raw = new String(bytes, StandardCharsets.UTF_8);
                digest.update(relative.getBytes(StandardCharsets.UTF_8));
                digest.update((byte) 0);
                digest.update(bytes);

                WikiPage page = parse(relative, raw);
                if (page == null) {
                    invalid.add(relative);
                    continue;
                }
                loaded.put(page.id(), page);
            } catch (IOException e) {
                throw new IllegalStateException("读取知识页失败：" + file, e);
            }
        }

        pages.clear();
        pages.putAll(loaded);

        long cost = System.currentTimeMillis() - start;
        Snapshot newSnapshot = new Snapshot(
                hex(digest.digest()),
                pages.size(),
                root.toString(),
                Instant.now(),
                cost,
                countBy(pages.values(), WikiPage::status),
                countBy(pages.values(), WikiPage::type),
                List.copyOf(invalid)
        );
        snapshot.set(newSnapshot);

        log.info("知识库已加载：{} 页，快照 {}，耗时 {} ms，来源 {}", pages.size(),
                newSnapshot.hash().substring(0, 12), cost, root);
        if (!invalid.isEmpty()) {
            log.warn("有 {} 个文件缺少有效 frontmatter，已跳过：{}", invalid.size(), invalid);
        }
        long drafts = pages.values().stream().filter(p -> !p.isAuthoritative()).count();
        if (drafts > 0) {
            log.info("其中 {} 页为 draft（可召回，但回答需提示原文待核）", drafts);
        }
    }

    /**
     * 全部页面（按 id 排序）。
     */
    public List<WikiPage> pages() {
        return List.copyOf(pages.values());
    }

    public Optional<WikiPage> byId(String id) {
        return Optional.ofNullable(pages.get(id));
    }

    public int size() {
        return pages.size();
    }

    public Snapshot snapshot() {
        return snapshot.get();
    }

    // ------------------------------------------------------------------ 内部

    private WikiPage parse(String relative, String raw) {
        FrontmatterParser.Parsed parsed = FrontmatterParser.parse(raw);
        String type = parsed.str("type");
        if (type == null || type.isBlank()) {
            return null;
        }
        String id = relative.startsWith("pages/") ? relative.substring("pages/".length()) : relative;
        if (id.endsWith(".md")) {
            id = id.substring(0, id.length() - 3);
        }
        List<WikiSource> sources = parsed.maps("sources").stream()
                .map(m -> new WikiSource(
                        str(m.get("id")),
                        str(m.get("resource")),
                        str(m.get("title"))))
                .toList();
        return new WikiPage(
                id,
                relative,
                type,
                defaultIfNull(parsed.str("title"), id),
                parsed.str("description"),
                defaultIfNull(parsed.str("status"), "stable"),
                parsed.verifiedBy(),
                parsed.strList("tags"),
                sources,
                parsed.body()
        );
    }

    private static String str(Object value) {
        return value == null ? null : String.valueOf(value).trim();
    }

    private static String defaultIfNull(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private static <T> Map<String, Long> countBy(Iterable<WikiPage> items,
                                                 java.util.function.Function<WikiPage, T> key) {
        Map<String, Long> result = new TreeMap<>();
        for (WikiPage page : items) {
            T k = key.apply(page);
            result.merge(k == null ? "?" : String.valueOf(k), 1L, Long::sum);
        }
        return result;
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    /**
     * 快照元信息。
     *
     * @param hash        目录内容哈希（路径 + 内容），改一个字就变
     * @param pageCount   页面数
     * @param root        快照根目录
     * @param loadedAt    加载时间
     * @param loadMillis  加载耗时（毫秒）
     * @param byStatus    按 status 分组计数
     * @param byType      按 type 分组计数
     * @param invalidFiles 缺少有效 frontmatter、被跳过的文件
     */
    public record Snapshot(
            String hash,
            int pageCount,
            String root,
            Instant loadedAt,
            long loadMillis,
            Map<String, Long> byStatus,
            Map<String, Long> byType,
            List<String> invalidFiles
    ) {
        public static Snapshot empty() {
            return new Snapshot("", 0, "", Instant.EPOCH, 0L, Map.of(), Map.of(), List.of());
        }

        public String shortHash() {
            return hash.length() >= 12 ? hash.substring(0, 12) : hash;
        }
    }
}
