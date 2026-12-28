package com.weave.model.model.dto.file;

/**
 * 单个对象的转正结果。
 * <p>
 * 逐项返回而不是让整批一起失败：一批里某个对象丢失
 * 不应该拖垮同一批其它资源，调用方只需重试失败项。
 *
 * @param tmpObjectName   请求里的临时 Key
 * @param finalObjectName 转正后的正式 Key；失败时为 {@code null}
 * @param code            结果码，成功为 200，失败为 file-service 的错误码
 */
public record FilePromoteItem(
        String tmpObjectName,
        String finalObjectName,
        Integer code
        ) {

    private static final int SUCCESS_CODE = 200;

    public static FilePromoteItem success(String tmpObjectName, String finalObjectName) {
        return new FilePromoteItem(tmpObjectName, finalObjectName, SUCCESS_CODE);
    }

    public static FilePromoteItem failure(String tmpObjectName, Integer code) {
        return new FilePromoteItem(tmpObjectName, null, code);
    }

    /**
     * 是否转正成功
     */
    public boolean succeeded() {
        return code != null && code == SUCCESS_CODE;
    }
}
