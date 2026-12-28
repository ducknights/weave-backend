package com.weave.user.model.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import com.weave.user.model.eunms.GenderEnum;

@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
public class UserInfoVo {
    /**
     * 用户id
     */
    private Long id;
    /**
     * 用户名
     */
    private String name;
    /**
     * 头像
     */
    private String avatar;
    /**
     * 性别
     */
    private GenderEnum gender;
    /**
     * 签名
     */
    private String motto;
    /**
     * 粉丝数
     */
    private Integer fansCont;
    /**
     * 关注数
     */
    private Integer followCont;
    /**
     * 发布帖子数
     */
    private Integer postCont;
    /**
     * 加入社团数
     */
    private Integer joinedClubCont;
}
