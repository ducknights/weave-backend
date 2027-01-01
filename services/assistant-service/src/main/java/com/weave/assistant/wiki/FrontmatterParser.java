package com.weave.assistant.wiki;

import org.yaml.snakeyaml.Yaml;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * 极简 frontmatter 解析：只处理 OKF 页面实际用到的形态，不追求通用 YAML。
 * <p>
 * 页面格式约束见 weave-wiki 仓库的 {@code schema.md}：
 * <pre>
 * ---
 * type: Rule
 * title: ...
 * sources:
 *   - id: sg-xxx
 *     resource: /raw/StudentGuide2020.md#pdf=203
 *     title: ...
 * verified: { by: human:ducknights, at: 2027-01-01T03:20:00Z }
 * ---
 * 正文
 * </pre>
 */
public final class FrontmatterParser {

    private FrontmatterParser() {
    }

    /**
     * @return 解析结果；没有 frontmatter 时返回空 map + 全文
     */
    @SuppressWarnings("unchecked")
    public static Parsed parse(String raw) {
        if (raw == null || !raw.startsWith("---")) {
            return new Parsed(Collections.emptyMap(), raw == null ? "" : raw);
        }
        int end = raw.indexOf("\n---", 3);
        if (end < 0) {
            return new Parsed(Collections.emptyMap(), raw);
        }
        String header = raw.substring(3, end);
        int bodyStart = raw.indexOf('\n', end + 1);
        String body = bodyStart < 0 ? "" : raw.substring(bodyStart + 1);

        Object loaded = new Yaml().load(header);
        Map<String, Object> values = loaded instanceof Map ? (Map<String, Object>) loaded : Collections.emptyMap();
        return new Parsed(values, body);
    }

    /**
     * @param values frontmatter 键值
     * @param body   去掉 frontmatter 的正文
     */
    public record Parsed(Map<String, Object> values, String body) {

        public String str(String key) {
            Object v = values.get(key);
            return v == null ? null : String.valueOf(v).trim();
        }

        @SuppressWarnings("unchecked")
        public List<String> strList(String key) {
            Object v = values.get(key);
            if (!(v instanceof List)) {
                return List.of();
            }
            return ((List<Object>) v).stream().map(String::valueOf).toList();
        }

        /**
         * {@code sources} 可能写成 list，也可能写成单个 mapping。
         */
        @SuppressWarnings("unchecked")
        public List<Map<String, Object>> maps(String key) {
            Object v = values.get(key);
            if (v instanceof List<?> list) {
                return list.stream()
                        .filter(Map.class::isInstance)
                        .map(o -> (Map<String, Object>) o)
                        .toList();
            }
            if (v instanceof Map) {
                return List.of((Map<String, Object>) v);
            }
            return List.of();
        }

        /**
         * {@code verified} 可能是 {@code {by, at}}，也可能是 {@code [{by, at}, ...]}。
         * 取最后一次审定的 by。
         */
        @SuppressWarnings("unchecked")
        public String verifiedBy() {
            Object v = values.get("verified");
            if (v instanceof List<?> list) {
                String last = null;
                for (Object o : list) {
                    if (o instanceof Map) {
                        Object by = ((Map<String, Object>) o).get("by");
                        if (by != null) {
                            last = String.valueOf(by).trim();
                        }
                    }
                }
                return last;
            }
            if (v instanceof Map) {
                Object by = ((Map<String, Object>) v).get("by");
                return by == null ? null : String.valueOf(by).trim();
            }
            return null;
        }
    }
}
