package com.eduai.system.dto;

import lombok.Data;

/**
 * 管理员 - 设置用户智学点（绝对值） DTO
 */
@Data
public class AdminUserPointsDTO {

    /** 目标智学点余额（0 ~ 99999999） */
    private Integer points;
}
