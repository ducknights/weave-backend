package com.weave.assistant.wiki;

import java.util.List;

/**
 * 一个知识页的只读视图。
 *
 * @param id          页 id，等于相对 {@code pages/} 的路径去掉 {@code .md}，如 {@code 学籍/学分与绩点}
 * @param file        相对快照根目录的路径，如 {@code pages/学籍/学分与绩点.md}
 * @param type        OKF 的 type：Rule / Process / Reference
 * @param title       标题
 * @param description 一句话说明，选页时当摘要用
 * @param status      draft / stable / deprecated
 * @param verifiedBy  审定者（{@code human:xxx} / {@code agent:xxx}），未核定为 null
 * @param tags        标签
 * @param sources     来源列表
 * @param body        去掉 frontmatter 后的正文
 */
public record WikiPage(
        String id,
        String file,
        String type,
        String title,
        String description,
        String status,
        String verifiedBy,
        List<String> tags,
        List<WikiSource> sources,
        String body
) {

    /**
     * 是否可直接作为作答依据：只有 stable 才算「已核定」。
     * draft 页仍可被召回，但回答时需要附上「原文存在待核疑点」的提示。
     */
    public boolean isAuthoritative() {
        return "stable".equals(status);
    }

    /**
     * 选页时用于打分的文本：标题权重最高，其次是描述，最后是正文。
     */
    public String searchableText() {
        return (title == null ? "" : title) + "\n"
                + (description == null ? "" : description) + "\n"
                + (tags == null ? "" : String.join(" ", tags)) + "\n"
                + (body == null ? "" : body);
    }
}
