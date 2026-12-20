package com.weave.post.feign;

import com.weave.post.exception.BusinessException;
import com.weave.post.model.enums.DraftApiStatus;
import feign.FeignException;

/**
 * 把 file-service 的 HTTP 错误翻译成草稿侧的业务错误码。
 * <p>
 * 内容服务已经在本地做过类型/大小/归属校验，所以这里的 4xx 大多是"本地配置与签发侧不一致"的信号，
 * 由调用方按接口语义决定 400 映射成哪个码（如 multipart/init 的 400 一般是未达分片阈值）。
 */
public final class UploadErrors {

    private UploadErrors() {
    }

    /**
     * @param badRequest 该接口 400 时对应的草稿侧错误码
     */
    public static BusinessException translate(FeignException e, DraftApiStatus badRequest) {
        return switch (e.status()) {
            case 400 -> new BusinessException(badRequest);
            case 401 -> new BusinessException(DraftApiStatus.UNAUTHORIZED);
            case 403 -> new BusinessException(DraftApiStatus.FILE_ACCESS_DENIED);
            case 404 -> new BusinessException(DraftApiStatus.FILE_NOT_FOUND);
            case 429 -> new BusinessException(DraftApiStatus.TOO_MANY_FILES);
            case 503 -> new BusinessException(DraftApiStatus.UPLOAD_DISABLED);
            default -> new BusinessException(DraftApiStatus.UPLOAD_SERVICE_UNAVAILABLE);
        };
    }
}
