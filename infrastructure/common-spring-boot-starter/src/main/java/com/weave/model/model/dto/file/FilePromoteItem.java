package com.weave.model.model.dto.file;

/**
 * 单个对象的转正结果。
 * <p>
 * 逐项返回而不是让整批一起失败：一批里某个对象丢失（用户没传成功、已过期被清理）
 * 不应该拖垮同一批其它资源，调用方只需重试失败项。
 *
 * @param tmpObjectName 请求里的临时 Key
 * @param objectName    转正后的正式 Key；失败时为 {@code null}
 * @param code          结果码（成功 200；失败沿用 file-service 的 UploadApiStatus code）
 * @param error         失败原因；成功时为 {@code null}
 */
public record FilePromoteItem(String tmpObjectName, String objectName, int code, String error) {

    public static FilePromoteItem success(String tmpObjectName, String objectName) {
        return new FilePromoteItem(tmpObjectName, objectName, 200, null);
    }

    public static FilePromoteItem failure(String tmpObjectName, int code, String error) {
        return new FilePromoteItem(tmpObjectName, null, code, error);
    }

    public boolean succeeded() {
        return error == null && objectName != null;
    }
}
