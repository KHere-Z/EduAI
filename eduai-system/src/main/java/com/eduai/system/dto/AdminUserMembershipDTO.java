package com.eduai.system.dto;

import lombok.Data;

/**
 * 管理员 - 按天开通/续期会员 DTO
 */
@Data
public class AdminUserMembershipDTO {

    /** 会员期限（天，1 ~ 3650） */
    private Integer days;
}
