package com.weave.model.constant;

/**
 * Socket.IO 事件名常量。
 * <p>
 * 放在公共模块而不是某一个服务里：事件名是<b>推送生产方</b>（各业务服务）与
 * <b>推送服务端</b>（ws-service）之间的契约，两处各抄一份迟早会不一致。
 */
public final class PushEvent {

    private PushEvent() {
    }

    // ==================== 私信域 ====================
    /** 服务端推送消息 */
    public static final String MESSAGE_PUSH = "message:push";

    // ==================== 通知域 ====================
    /** 服务端推送单条通知 */
    public static final String NOTIFICATION_PUSH = "notification:push";
    /** 服务端推送未读计数 */
    public static final String NOTIFICATION_UNREAD = "notification:unread";
}