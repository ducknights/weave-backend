package com.weave.post.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.weave.post.model.entity.DraftUploadRecord;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface DraftUploadRecordMapper extends BaseMapper<DraftUploadRecord> {

    /**
     * 查询超过保留期仍未被引用的上传记录。
     */
    @Select("SELECT * FROM draft_upload_record "
            + "WHERE status = 'PENDING' AND created_time < #{deadline} "
            + "ORDER BY id LIMIT #{limit}")
    List<DraftUploadRecord> selectExpiredPending(@Param("deadline") LocalDateTime deadline,
                                                 @Param("limit") int limit);

    /**
     * 把上传记录标记为已被草稿引用。
     */
    @Update("UPDATE draft_upload_record SET status = 'REFERENCED', updated_time = NOW() "
            + "WHERE object_name = #{objectName} AND user_id = #{userId}")
    int markReferenced(@Param("objectName") String objectName, @Param("userId") Long userId);

    /**
     * 把不再被草稿引用的记录退回 PENDING，交给清理任务处理。
     */
    @Update("UPDATE draft_upload_record SET status = 'PENDING', updated_time = NOW() "
            + "WHERE object_name = #{objectName} AND user_id = #{userId} AND status = 'REFERENCED'")
    int markUnreferenced(@Param("objectName") String objectName, @Param("userId") Long userId);

    /**
     * 删除单条上传登记（放弃分片上传、或上传结果校验失败时使用）。
     */
    @Delete("DELETE FROM draft_upload_record "
            + "WHERE object_name = #{objectName} AND user_id = #{userId}")
    int deleteByObjectName(@Param("objectName") String objectName, @Param("userId") Long userId);
}
