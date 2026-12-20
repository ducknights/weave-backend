package com.weave.post.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.weave.post.model.entity.FileObjectRecord;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface FileObjectRecordMapper extends BaseMapper<FileObjectRecord> {

    /**
     * 查询超过保留期仍未被引用的已转正对象。
     */
    @Select("SELECT * FROM file_object_record "
            + "WHERE status = 'PENDING' AND created_time < #{deadline} "
            + "ORDER BY id LIMIT #{limit}")
    List<FileObjectRecord> selectExpiredPending(@Param("deadline") LocalDateTime deadline,
                                                @Param("limit") int limit);

    /**
     * 登记一条"已转正、待确认"的记录；Key 已存在时不改写状态。
     * <p>
     * 用 INSERT ... ON DUPLICATE KEY 而不是先查后插：并发重复确认同一个 Key 时不会报重复键，
     * 也不会把已经是 REFERENCED 的记录打回 PENDING（避免清理任务误删仍在被引用的对象）。
     */
    @Insert("INSERT INTO file_object_record "
            + "(user_id, purpose, object_key, file_size, content_type, status, created_time, updated_time) "
            + "VALUES (#{userId}, #{purpose}, #{objectKey}, #{fileSize}, #{contentType}, 'PENDING', NOW(), NOW()) "
            + "ON DUPLICATE KEY UPDATE updated_time = updated_time")
    int insertPendingIfAbsent(@Param("userId") Long userId,
                              @Param("purpose") String purpose,
                              @Param("objectKey") String objectKey,
                              @Param("fileSize") Long fileSize,
                              @Param("contentType") String contentType);

    /**
     * 把已转正对象标记为已被业务引用。
     */
    @Update("UPDATE file_object_record SET status = 'REFERENCED', updated_time = NOW() "
            + "WHERE object_key = #{objectKey} AND user_id = #{userId}")
    int markReferenced(@Param("objectKey") String objectKey, @Param("userId") Long userId);

    /**
     * 把不再被引用的对象退回 PENDING，交给清理任务在保留期后删除。
     */
    @Update("UPDATE file_object_record SET status = 'PENDING', updated_time = NOW() "
            + "WHERE object_key = #{objectKey} AND user_id = #{userId} AND status = 'REFERENCED'")
    int markUnreferenced(@Param("objectKey") String objectKey, @Param("userId") Long userId);

    /**
     * 删除单条记录（校验失败、清理完成时使用）。
     */
    @Delete("DELETE FROM file_object_record WHERE object_key = #{objectKey} AND user_id = #{userId}")
    int deleteByObjectKey(@Param("objectKey") String objectKey, @Param("userId") Long userId);
}
