package com.weave.post.task;

import com.weave.post.service.DraftUploadService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 直传文件清理任务：删除超过保留期仍未被草稿引用的对象。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DraftUploadCleanupTask {

    private final DraftUploadService draftUploadService;

    @Scheduled(cron = "${weave.file.direct-upload.cleanup-cron:0 0 4 * * ?}")
    public void cleanupExpiredUploads() {
        try {
            int count = draftUploadService.cleanupExpired();
            if (count > 0) {
                log.info("直传文件清理完成，共清理 {} 个", count);
            }
        } catch (Exception e) {
            log.error("直传文件清理任务执行失败", e);
        }
    }
}
