package com.weave.file.policy;

/**
 * 对象 Key 的唯一布局规则。
 * <p>
 * 正式：{@code {userId}/{uuid}.{ext}}；临时：{@code tmp/{userId}/{uuid}.{ext}}。
 * Key 不携带业务用途，也没有月份分段——对象存储不需要人可读的分层，
 * 用第一段 userId 做归属即可。
 */
public final class ObjectKeys {

    /**
     * 临时对象前缀；转正就是去掉这一层
     */
    public static final String TMP_PREFIX = "tmp/";

    private ObjectKeys() {
    }

    /**
     * 生成临时对象 Key
     */
    public static String tmp(Long userId, String objectId, String extension) {
        return TMP_PREFIX + finalKey(userId, objectId, extension);
    }

    /**
     * 生成正式对象 Key
     */
    public static String finalKey(Long userId, String objectId, String extension) {
        return userId + "/" + objectId + "." + extension;
    }

    /**
     * 是否为临时 Key
     */
    public static boolean isTmp(String objectName) {
        return objectName != null && objectName.startsWith(TMP_PREFIX);
    }

    /**
     * 临时 Key 是否属于指定用户
     */
    public static boolean isTmpOwnedBy(String objectName, Long userId) {
        return objectName != null && userId != null
                && objectName.startsWith(TMP_PREFIX + userId + "/");
    }

    /**
     * 临时 Key → 正式 Key（去掉 tmp/）
     */
    public static String toFinal(String tmpObjectName) {
        if (!isTmp(tmpObjectName)) {
            throw new IllegalArgumentException("不是临时对象 Key: " + tmpObjectName);
        }
        return tmpObjectName.substring(TMP_PREFIX.length());
    }

    /**
     * 是否属于指定用户的正式 Key
     */
    public static boolean isOwnedBy(String objectName, Long userId) {
        return objectName != null && userId != null
                && !isTmp(objectName)
                && objectName.startsWith(userId + "/");
    }
}
