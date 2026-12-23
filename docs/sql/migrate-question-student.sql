-- ============================================================
-- EduAI 题目-学生关联表（多对多中间表）
-- 版本: v1
-- 适用: MySQL 8.0+
-- 背景: 老师上传错题支持多选学生，question_bank 只有单个 student_id，
--       新增 question_student 存完整归属；question_bank.student_id 保留为
--       「首学生/兼容字段」。查询与权限以关联表为准，老数据无关联行时回退单列。
-- ============================================================

USE `eduai`;

CREATE TABLE IF NOT EXISTS `question_student` (
    `id`          BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
    `question_id` BIGINT NOT NULL COMMENT '题目ID → question_bank.id',
    `student_id`  BIGINT NOT NULL COMMENT '学生ID → students.id',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_question_student` (`question_id`, `student_id`),
    INDEX `idx_qs_student` (`student_id`),
    CONSTRAINT `fk_qs_question` FOREIGN KEY (`question_id`) REFERENCES `question_bank`(`id`) ON DELETE CASCADE,
    CONSTRAINT `fk_qs_student`  FOREIGN KEY (`student_id`)  REFERENCES `students`(`id`)     ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='题目-学生关联表(错题多学生归属)';

-- 回填：存量 question_bank.student_id IS NOT NULL 的题目写入关联表
INSERT IGNORE INTO `question_student` (`question_id`, `student_id`)
SELECT `id`, `student_id`
FROM `question_bank`
WHERE `student_id` IS NOT NULL;

-- 老师上传的错题进度改为按学生隔离（student_question_progress），
-- 把存量单学生老师错题的题行进度迁移过去（已有进度行则保留不动）
INSERT IGNORE INTO `student_question_progress` (`student_id`, `question_id`, `mastery`, `completed`)
SELECT `student_id`, `id`, COALESCE(`mastery`, 'UNMASTERED'), COALESCE(`completed`, 0)
FROM `question_bank`
WHERE `source` <> 'STUDENT' AND `type` = 'WRONG' AND `student_id` IS NOT NULL;
