package com.weave.assistant.wiki;

/**
 * 页面的一条来源（OKF frontmatter 里的 {@code sources[]}）。
 *
 * @param id       ／ 取值在页内唯一，正文脚注用这个 id 引用
 * @param resource 指向原文的路径，例如 {@code /raw/StudentGuide2020.md#pdf=203}
 * @param title    来源标题（章节／条款／表名）
 */
public record WikiSource(String id, String resource, String title) {
}
