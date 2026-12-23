package com.eduai.system.service.impl;

import cn.dev33.satoken.stp.StpUtil;
import com.eduai.common.BusinessException;
import com.eduai.security.entity.User;
import com.eduai.security.repository.UserRepository;
import com.eduai.system.dto.QuestionUpdateDTO;
import com.eduai.system.dto.QuestionUploadDTO;
import com.eduai.system.entity.Question;
import com.eduai.system.entity.QuestionKnowledgePoint;
import com.eduai.system.entity.QuestionStudent;
import com.eduai.system.entity.Student;
import com.eduai.system.entity.StudentEnrollment;
import com.eduai.system.entity.StudentQuestionProgress;
import com.eduai.system.entity.TeacherStudent;
import com.eduai.system.repository.KnowledgePointRepository;
import com.eduai.system.repository.QuestionKnowledgePointRepository;
import com.eduai.system.repository.QuestionRepository;
import com.eduai.system.repository.QuestionStudentRepository;
import com.eduai.system.repository.StudentEnrollmentRepository;
import com.eduai.system.repository.StudentQuestionProgressRepository;
import com.eduai.system.repository.StudentRepository;
import com.eduai.system.repository.TeacherStudentRepository;
import com.eduai.system.service.ImageStorageService;
import com.eduai.system.service.QuestionBankService;
import com.eduai.system.vo.QuestionPageVO;
import com.eduai.system.vo.QuestionVO;
import com.eduai.system.vo.StudentBriefVO;
import jakarta.persistence.criteria.Predicate;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.stream.Collectors;

/**
 * 题库 Service 实现
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class QuestionBankServiceImpl implements QuestionBankService {

    private final QuestionRepository questionRepository;
    private final QuestionKnowledgePointRepository questionKnowledgePointRepository;
    private final QuestionStudentRepository questionStudentRepository;
    private final StudentRepository studentRepository;
    private final UserRepository userRepository;
    private final KnowledgePointRepository knowledgePointRepository;
    private final TeacherStudentRepository teacherStudentRepository;
    private final StudentEnrollmentRepository studentEnrollmentRepository;
    private final StudentQuestionProgressRepository studentQuestionProgressRepository;
    private final ImageStorageService imageStorageService;

    /** 题型白名单（与前端上传表单/筛选栏一致） */
    private static final Set<String> VALID_QUESTION_TYPES = Set.of("选择题", "填空题", "计算题", "解答题");

    /** 校验题型：空白视为未设置返回 null，非白名单值拒绝 */
    private String normalizeQuestionType(String questionType) {
        if (questionType == null || questionType.isBlank()) {
            return null;
        }
        String trimmed = questionType.trim();
        if (!VALID_QUESTION_TYPES.contains(trimmed)) {
            throw new BusinessException(400, "题型无效，仅支持：选择题、填空题、计算题、解答题");
        }
        return trimmed;
    }

    /** 合法题目类型（来源）：NEW=新题 / WRONG=错题 */
    private static final Set<String> VALID_TYPES = Set.of("NEW", "WRONG");

    /** 校验题目类型：空白视为未传返回 null，非白名单值拒绝 */
    private String normalizeType(String type) {
        if (type == null || type.isBlank()) {
            return null;
        }
        String trimmed = type.trim();
        if (!VALID_TYPES.contains(trimmed)) {
            throw new BusinessException(400, "来源无效，仅支持：NEW、WRONG");
        }
        return trimmed;
    }

    /** 校验学生与当前老师存在绑定关系（UID 关联写入 teacher_student） */
    private void checkStudentBoundToTeacher(Long teacherId, Long studentId) {
        if (teacherStudentRepository.findByTeacherIdAndStudentId(teacherId, studentId).isEmpty()) {
            throw new BusinessException(400, "该学生未与当前老师绑定");
        }
    }

    /** 规整学生ID列表：去 null、去重、保序 */
    private List<Long> normalizeStudentIds(List<Long> ids) {
        if (ids == null || ids.isEmpty()) return Collections.emptyList();
        Set<Long> set = new LinkedHashSet<>();
        for (Long id : ids) {
            if (id != null) set.add(id);
        }
        return new ArrayList<>(set);
    }

    /** 错题目标学生集合：studentIds 非空优先，否则回退 [studentId] */
    private List<Long> resolveTargetStudentIds(List<Long> studentIds, Long studentId) {
        List<Long> ids = normalizeStudentIds(studentIds);
        if (ids.isEmpty() && studentId != null) {
            ids = List.of(studentId);
        }
        return ids;
    }

    /** 逐个校验学生与当前老师存在绑定关系 */
    private void checkStudentsBoundToTeacher(Long teacherId, List<Long> studentIds) {
        for (Long sid : studentIds) {
            checkStudentBoundToTeacher(teacherId, sid);
        }
    }

    /**
     * 题目 → 关联学生ID列表映射。
     * 优先 question_student 关联表；老数据无关联行时回退 question_bank.student_id。
     * 首个学生与 question_bank.student_id 对齐。
     */
    private Map<Long, List<Long>> loadStudentIdsMap(List<Question> questions) {
        if (questions == null || questions.isEmpty()) return Collections.emptyMap();
        List<Long> qids = questions.stream()
                .map(Question::getId)
                .filter(Objects::nonNull)
                .collect(Collectors.toList());
        Map<Long, List<Long>> rel = new HashMap<>();
        if (!qids.isEmpty()) {
            for (QuestionStudent qs : questionStudentRepository.findByQuestionIdInOrderByIdAsc(qids)) {
                rel.computeIfAbsent(qs.getQuestionId(), k -> new ArrayList<>()).add(qs.getStudentId());
            }
        }
        Map<Long, List<Long>> result = new HashMap<>();
        for (Question q : questions) {
            List<Long> ids = rel.get(q.getId());
            if (ids == null || ids.isEmpty()) {
                ids = q.getStudentId() != null ? List.of(q.getStudentId()) : Collections.emptyList();
            } else if (q.getStudentId() != null && ids.contains(q.getStudentId())) {
                ids = new ArrayList<>(ids);
                ids.remove(q.getStudentId());
                ids.add(0, q.getStudentId());
            }
            result.put(q.getId(), ids);
        }
        return result;
    }

    /** 单题关联学生ID列表 */
    private List<Long> loadStudentIds(Question q) {
        if (q == null || q.getId() == null) return Collections.emptyList();
        return loadStudentIdsMap(List.of(q)).getOrDefault(q.getId(), Collections.emptyList());
    }

    /** 当前老师是否绑定了该题任一关联学生 */
    private boolean isBoundToAnyQuestionStudent(Long teacherId, Question q) {
        for (Long sid : loadStudentIds(q)) {
            if (teacherStudentRepository.findByTeacherIdAndStudentId(teacherId, sid).isPresent()) {
                return true;
            }
        }
        return false;
    }

    /** 重建题目-学生关联：先清后写（首个学生即 question_bank.student_id） */
    private void replaceStudentLinks(Long questionId, List<Long> studentIds) {
        questionStudentRepository.deleteByQuestionId(questionId);
        // 强制 flush：避免新旧关联存在重叠学生时撞 uk_question_student 唯一约束
        questionStudentRepository.flush();
        if (studentIds == null || studentIds.isEmpty()) return;
        List<QuestionStudent> links = studentIds.stream()
                .map(sid -> QuestionStudent.builder()
                        .questionId(questionId)
                        .studentId(sid)
                        .build())
                .collect(Collectors.toList());
        questionStudentRepository.saveAll(links);
    }

    /** 学生错题查询条件：type=WRONG 且关联学生包含该学生（关联表优先，回退单列 student_id） */
    private Specification<Question> wrongQuestionsOfStudentSpec(Long studentId, String subject) {
        List<Long> linkedQuestionIds = questionStudentRepository.findQuestionIdsByStudentId(studentId);
        return (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(cb.equal(root.get("type"), "WRONG"));
            if (subject != null && !subject.isBlank()) {
                predicates.add(cb.equal(root.get("subject"), subject));
            }
            Predicate linked = linkedQuestionIds.isEmpty()
                    ? cb.disjunction()
                    : root.get("id").in(linkedQuestionIds);
            predicates.add(cb.or(linked, cb.equal(root.get("studentId"), studentId)));
            return cb.and(predicates.toArray(new Predicate[0]));
        };
    }

    /** 校验当前用户是否为教师（roleType=3） */
    private void checkTeacher() {
        Long userId = StpUtil.getLoginIdAsLong();
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new BusinessException(401, "用户不存在"));
        if (user.getRoleType() != 3) {
            throw new BusinessException(403, "仅教师可访问");
        }
    }

    /** 校验当前用户是否为学生（roleType=4） */
    private Student checkStudent() {
        Long userId = StpUtil.getLoginIdAsLong();
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new BusinessException(401, "用户不存在"));
        if (user.getRoleType() != 4) {
            throw new BusinessException(403, "仅学生可访问");
        }
        // 查找学生档案
        return studentRepository.findByUserId(userId)
                .orElseThrow(() -> new BusinessException(404, "学生档案不存在，请联系管理员"));
    }

    /** 获取当前用户ID */
    private Long getCurrentUserId() {
        return StpUtil.getLoginIdAsLong();
    }

    /**
     * 老师是否可管理（编辑/删除）某题：
     * 老师自建题(source!=STUDENT)仅本人可管；学生错题(source=STUDENT)绑定老师可管。
     */
    private boolean canManageQuestion(Question q, Long teacherId) {
        if ("STUDENT".equals(q.getSource())) {
            return isBoundToAnyQuestionStudent(teacherId, q);
        }
        return q.getTeacherId() != null && q.getTeacherId().equals(teacherId);
    }

    // ==================== 老师端 ====================

    @Override
    @Transactional(readOnly = true)
    public QuestionPageVO listTeacherQuestions(int page, int pageSize, String subject,
                                               Long kpId, String type, Long studentId,
                                               String gradeLevel, String date,
                                               String questionType) {
        checkTeacher();

        // 知识点筛选：提前从中间表取题目ID，避免 CSV 列 LIKE 全表扫描
        List<Long> kpQuestionIds = kpId != null
                ? questionKnowledgePointRepository.findQuestionIdsByKnowledgePointId(kpId)
                : null;
        Specification<Question> spec = buildTeacherQuestionSpec(subject, kpQuestionIds, type, studentId, gradeLevel, date, questionType);
        Pageable pageable = PageRequest.of(page - 1, pageSize, Sort.by(Sort.Direction.DESC, "id"));
        Page<Question> questionPage = questionRepository.findAll(spec, pageable);

        // 批量查询老师名称
        Set<Long> teacherIds = questionPage.getContent().stream()
                .map(Question::getTeacherId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Map<Long, String> teacherNameMap = teacherIds.isEmpty()
                ? Collections.emptyMap()
                : userRepository.findAllById(teacherIds).stream()
                        .collect(Collectors.toMap(User::getId, u -> u.getRealName() != null ? u.getRealName() : u.getUsername()));

        // 批量解析知识点 ID → 名称
        Map<Long, String> kpNameMap = resolveKpNameMap(questionPage.getContent());

        List<QuestionVO> list = toVOList(questionPage.getContent(), teacherNameMap, kpNameMap);

        return QuestionPageVO.builder()
                .list(list)
                .total(questionPage.getTotalElements())
                .page(page)
                .pageSize(pageSize)
                .build();
    }

    @Override
    @Transactional(readOnly = true)
    public QuestionVO getQuestion(Long id) {
        checkTeacher();
        Long teacherId = getCurrentUserId();

        Question q = questionRepository.findById(id)
                .orElseThrow(() -> new BusinessException(404, "题目不存在"));
        // 私域题仅上传老师可见；共享题所有老师可见；学生错题(source=STUDENT)仅绑定老师可见
        boolean boundStudentQ = "STUDENT".equals(q.getSource())
                && isBoundToAnyQuestionStudent(teacherId, q);
        if (!Boolean.TRUE.equals(q.getShared()) && !teacherId.equals(q.getTeacherId()) && !boundStudentQ) {
            throw new BusinessException(403, "无权访问他人私域题目");
        }

        Map<Long, String> teacherNameMap = Collections.emptyMap();
        if (q.getTeacherId() != null) {
            teacherNameMap = userRepository.findById(q.getTeacherId())
                    .map(u -> Map.of(u.getId(), u.getRealName() != null ? u.getRealName() : u.getUsername()))
                    .orElse(Collections.emptyMap());
        }

        Map<Long, String> kpNameMap = resolveKpNameMap(List.of(q));
        return toVOList(List.of(q), teacherNameMap, kpNameMap).get(0);
    }

    @Override
    @Transactional
    public QuestionVO updateQuestion(Long id, QuestionUpdateDTO dto) {
        checkTeacher();
        Long teacherId = getCurrentUserId();

        Question q = questionRepository.findById(id)
                .orElseThrow(() -> new BusinessException(404, "题目不存在"));
        // 鉴权：老师自建题仅本人可改；学生错题(source=STUDENT)绑定老师可改
        if (!canManageQuestion(q, teacherId)) {
            throw new BusinessException(403, "无权修改他人题目");
        }

        // 只更新非null字段
        if (dto.getTitle() != null) q.setTitle(dto.getTitle());
        if (dto.getAnswer() != null) q.setAnswer(dto.getAnswer());
        if (dto.getKnowledgePointIds() != null) {
            q.setKnowledgePointIds(dto.getKnowledgePointIds());
            replaceKnowledgePointLinks(id, dto.getKnowledgePointIds());
        }
        if (dto.getDifficulty() != null) q.setDifficulty(dto.getDifficulty());
        if (dto.getGradeLevel() != null) {
            if (dto.getGradeLevel().isBlank()) {
                throw new BusinessException(400, "请选择题目的年级·学期");
            }
            q.setGradeLevel(dto.getGradeLevel().trim());
        }
        if (dto.getDiagramImageUrl() != null) q.setDiagramImageUrl(imageStorageService.persistIfBase64(dto.getDiagramImageUrl(), "diagram"));
        if (dto.getDiagramStatus() != null) q.setDiagramStatus(dto.getDiagramStatus());
        if (dto.getTeacherAnalysis() != null) q.setTeacherAnalysis(dto.getTeacherAnalysis());
        if (dto.getTeacherAnalysisImage() != null) q.setTeacherAnalysisImage(imageStorageService.persistImages(dto.getTeacherAnalysisImage(), "\n", "analysis"));
        if (dto.getTeacherAnalysisImageType() != null) q.setTeacherAnalysisImageType(dto.getTeacherAnalysisImageType());
        if (dto.getMastery() != null) q.setMastery(dto.getMastery());
        if (dto.getCompleted() != null) q.setCompleted(dto.getCompleted());
        if (dto.getAnalysis() != null) q.setAnalysis(dto.getAnalysis());
        if (dto.getSolution() != null) q.setSolution(dto.getSolution());
        if (dto.getErrorType() != null) q.setErrorType(dto.getErrorType());
        String questionType = normalizeQuestionType(dto.getQuestionType());
        if (questionType != null) q.setQuestionType(questionType);
        // 题目类型（新题/错题）与错题所属学生：学生错题归属由学生端决定，老师端不可改
        List<Long> newStudentIds = null;
        if (!"STUDENT".equals(q.getSource())
                && (dto.getType() != null || dto.getStudentId() != null || dto.getStudentIds() != null)) {
            String dtoType = normalizeType(dto.getType());
            String finalType = dtoType != null ? dtoType : (q.getType() != null ? q.getType() : "NEW");
            if ("WRONG".equals(finalType)) {
                List<Long> targetStudentIds;
                if (dto.getStudentIds() != null) {
                    // 新字段优先：整体替换归属（空列表时回退单值 studentId）
                    targetStudentIds = resolveTargetStudentIds(dto.getStudentIds(), dto.getStudentId());
                } else if (dto.getStudentId() != null) {
                    targetStudentIds = List.of(dto.getStudentId());
                } else {
                    // 本次未传学生字段：沿用现有归属
                    targetStudentIds = resolveTargetStudentIds(loadStudentIds(q), q.getStudentId());
                }
                if (targetStudentIds.isEmpty()) {
                    throw new BusinessException(400, "错题必须指定学生");
                }
                checkStudentsBoundToTeacher(teacherId, targetStudentIds);
                q.setType("WRONG");
                q.setStudentId(targetStudentIds.get(0));
                newStudentIds = targetStudentIds;
            } else {
                // 改回新题时必须清掉旧学生归属，避免「学生(仅错题)」筛选挂到不该有的 studentId
                q.setType("NEW");
                q.setStudentId(null);
                newStudentIds = Collections.emptyList();
            }
        }
        if (dto.getShared() != null) {
            // 学生错题(source=STUDENT)不可转共享，恒私有
            q.setShared("STUDENT".equals(q.getSource()) ? Boolean.FALSE : dto.getShared());
        }

        q = questionRepository.save(q);
        if (newStudentIds != null) {
            replaceStudentLinks(id, newStudentIds);
        }
        log.info("教师{} 更新题目: id={}", getCurrentUserId(), id);

        return getQuestion(id);
    }

    @Override
    @Transactional
    public QuestionVO uploadQuestion(QuestionUploadDTO dto) {
        checkTeacher();
        Long teacherId = getCurrentUserId();

        // 年级·学期必填：与前端表单校验形成双保险
        if (dto.getGradeLevel() == null || dto.getGradeLevel().isBlank()) {
            throw new BusinessException(400, "请选择题目的年级·学期");
        }

        String type = normalizeType(dto.getType());
        if (type == null) type = "NEW";
        List<Long> studentIds = Collections.emptyList();
        if ("WRONG".equals(type)) {
            studentIds = resolveTargetStudentIds(dto.getStudentIds(), dto.getStudentId());
            if (studentIds.isEmpty()) {
                throw new BusinessException(400, "错题必须指定学生");
            }
            checkStudentsBoundToTeacher(teacherId, studentIds);
        }
        Long studentId = studentIds.isEmpty() ? null : studentIds.get(0);

        Question q = Question.builder()
                .subject(dto.getSubject())
                .type(type)
                .studentId(studentId)
                .source("TEACHER")
                .teacherId(teacherId)
                .title(dto.getTitle())
                .answer(dto.getAnswer())
                .knowledgePointIds(dto.getKnowledgePointIds())
                .difficulty(dto.getDifficulty())
                .gradeLevel(dto.getGradeLevel().trim())
                .originalImageUrl(imageStorageService.persistIfBase64(dto.getOriginalImageUrl(), "original"))
                .diagramImageUrl(imageStorageService.persistIfBase64(dto.getDiagramImageUrl(), "diagram"))
                .diagramStatus(dto.getDiagramStatus() != null ? dto.getDiagramStatus() : "NONE")
                .aiExtractedText(dto.getAiExtractedText())
                .teacherAnalysis(dto.getTeacherAnalysis())
                .teacherAnalysisImage(imageStorageService.persistImages(dto.getTeacherAnalysisImage(), "\n", "analysis"))
                .teacherAnalysisImageType(dto.getTeacherAnalysisImageType())
                .questionType(normalizeQuestionType(dto.getQuestionType()))
                .shared(dto.getShared() != null ? dto.getShared() : true)
                .mastery("UNMASTERED")
                .build();

        q = questionRepository.save(q);
        replaceKnowledgePointLinks(q.getId(), dto.getKnowledgePointIds());
        if (!studentIds.isEmpty()) {
            replaceStudentLinks(q.getId(), studentIds);
        }
        log.info("教师{} 上传题目: id={}, type={}, subject={}, studentIds={}, title={}", teacherId, q.getId(), q.getType(), q.getSubject(),
                studentIds, q.getTitle().length() > 30 ? q.getTitle().substring(0, 30) + "..." : q.getTitle());

        // 查询老师名称
        Map<Long, String> teacherNameMap = userRepository.findById(teacherId)
                .map(u -> Map.of(teacherId, u.getRealName() != null ? u.getRealName() : u.getUsername()))
                .orElse(Collections.emptyMap());

        Map<Long, String> kpNameMap = resolveKpNameMap(List.of(q));
        return toVOList(List.of(q), teacherNameMap, kpNameMap).get(0);
    }

    @Override
    @Transactional(readOnly = true)
    public List<StudentBriefVO> listTeacherStudents(String subject) {
        checkTeacher();
        Long teacherId = getCurrentUserId();

        // 查当前老师的所有学生关系
        List<TeacherStudent> tsList = teacherStudentRepository.findByTeacherId(teacherId);
        if (tsList.isEmpty()) return Collections.emptyList();

        // 按学科筛选：直接从 enrollment 表查（避免懒加载问题）
        Set<Long> filteredStudentIds;
        if (subject != null && !subject.isBlank()) {
            Set<Long> tsIds = tsList.stream().map(TeacherStudent::getId).collect(Collectors.toSet());
            List<StudentEnrollment> enrollments = studentEnrollmentRepository
                    .findByTeacherStudentIdInAndSubject(tsIds, subject);
            // 通过 enrollment → teacherStudent → student 反查学生ID
            Set<Long> matchedTsIds = enrollments.stream()
                    .map(StudentEnrollment::getTeacherStudentId)
                    .collect(Collectors.toSet());
            filteredStudentIds = tsList.stream()
                    .filter(ts -> matchedTsIds.contains(ts.getId()))
                    .map(TeacherStudent::getStudentId)
                    .collect(Collectors.toSet());
        } else {
            filteredStudentIds = tsList.stream()
                    .map(TeacherStudent::getStudentId)
                    .collect(Collectors.toSet());
        }

        if (filteredStudentIds.isEmpty()) return Collections.emptyList();

        // 批量查学生姓名和年级
        Map<Long, Student> studentMap = studentRepository.findAllById(filteredStudentIds).stream()
                .collect(Collectors.toMap(Student::getId, s -> s));

        return filteredStudentIds.stream()
                .map(sid -> {
                    Student s = studentMap.get(sid);
                    return StudentBriefVO.builder()
                            .studentId(sid)
                            .studentName(s != null ? s.getName() : "未知")
                            .grade(s != null ? s.getGrade() : null)
                            .build();
                })
                .collect(Collectors.toList());
    }

    @Override
    @Transactional(readOnly = true)
    public QuestionPageVO listTeacherStudentWrongQuestions(int page, int pageSize, String subject, Long studentId) {
        checkTeacher();
        Long teacherId = getCurrentUserId();

        // 1. 学生存在性校验（404）
        Student student = studentRepository.findById(studentId)
                .orElseThrow(() -> new BusinessException(404, "学生不存在"));

        // 2. 绑定关系校验（403）：teacherId ↔ studentId 必须存在绑定，否则无权查看
        boolean bound = teacherStudentRepository.findByTeacherIdAndStudentId(teacherId, studentId).isPresent();
        if (!bound) {
            throw new BusinessException(403, "未绑定该学生，无权查看");
        }

        // 3. 查该学生的错题（关联表包含该学生 / 兼容单列 student_id）
        Pageable pageable = PageRequest.of(page - 1, pageSize, Sort.by(Sort.Direction.DESC, "id"));
        Page<Question> questionPage = questionRepository.findAll(
                wrongQuestionsOfStudentSpec(studentId, subject), pageable);

        Map<Long, String> kpNameMap = resolveKpNameMap(questionPage.getContent());
        List<QuestionVO> list = toVOList(questionPage.getContent(), Collections.emptyMap(), kpNameMap);
        // 老师端按该学生查看错题时，掌握度/完成状态覆盖为学生的个人进度
        overlayProgress(list, studentId);

        log.info("老师{} 查看学生{}错题: subject={}, 共{}条", teacherId, studentId, subject, questionPage.getTotalElements());
        return QuestionPageVO.builder()
                .list(list)
                .total(questionPage.getTotalElements())
                .page(page)
                .pageSize(pageSize)
                .build();
    }

    @Override
    @Transactional
    public void deleteQuestion(Long id) {
        checkTeacher();
        Long teacherId = getCurrentUserId();

        Question q = questionRepository.findById(id)
                .orElseThrow(() -> new BusinessException(404, "题目不存在"));
        // 鉴权：老师自建题仅本人可删；学生错题(source=STUDENT)绑定老师可删
        if (!canManageQuestion(q, teacherId)) {
            throw new BusinessException(403, "无权删除他人题目");
        }

        questionStudentRepository.deleteByQuestionId(id);
        questionStudentRepository.flush();
        questionRepository.delete(q);
        log.info("教师{} 删除题目: id={}", teacherId, id);
    }

    // ==================== 学生端 ====================

    @Override
    @Transactional(readOnly = true)
    public QuestionPageVO listStudentWrongQuestions(int page, int pageSize, String subject) {
        Student student = checkStudent();

        Pageable pageable = PageRequest.of(page - 1, pageSize, Sort.by(Sort.Direction.DESC, "id"));

        Page<Question> questionPage = questionRepository.findAll(
                wrongQuestionsOfStudentSpec(student.getId(), subject), pageable);

        Map<Long, String> kpNameMap = resolveKpNameMap(questionPage.getContent());
        List<QuestionVO> list = toVOList(questionPage.getContent(), Collections.emptyMap(), kpNameMap);
        // 老师上传的错题进度按学生隔离存储，覆盖当前学生的个人进度
        overlayProgress(list, student.getId());

        return QuestionPageVO.builder()
                .list(list)
                .total(questionPage.getTotalElements())
                .page(page)
                .pageSize(pageSize)
                .build();
    }

    @Override
    @Transactional(readOnly = true)
    public QuestionPageVO listStudentNewQuestions(int page, int pageSize, String subject,
                                                   String gradeLevel, String questionType) {
        Student student = checkStudent();

        // 未传 gradeLevel 时，自动从学生档案读取年级
        if (gradeLevel == null || gradeLevel.isBlank()) {
            gradeLevel = student.getGrade();
        }

        // 解析逗号分隔的年级列表
        List<String> gradeList = new ArrayList<>();
        if (gradeLevel != null && !gradeLevel.isBlank()) {
            for (String g : gradeLevel.split(",")) {
                String trimmed = g.trim();
                if (!trimmed.isEmpty()) {
                    gradeList.add(trimmed);
                }
            }
        }

        // 获取学生的老师ID列表（用于私域题目可见性）
        List<Long> teacherUserIds = new ArrayList<>();
        try {
            teacherUserIds = teacherStudentRepository.findByStudentId(student.getId())
                    .stream().map(com.eduai.system.entity.TeacherStudent::getTeacherId).toList();
        } catch (Exception ignored) {}

        List<Long> finalTeacherUserIds = teacherUserIds;
        Pageable pageable = PageRequest.of(page - 1, pageSize, Sort.by(Sort.Direction.DESC, "id"));

        Specification<Question> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(cb.equal(root.get("type"), "NEW"));
            predicates.add(cb.equal(root.get("subject"), subject));

            if (!gradeList.isEmpty()) {
                Predicate gradeIn = root.get("gradeLevel").in(gradeList);
                Predicate gradeNull = cb.isNull(root.get("gradeLevel"));
                Predicate gradeEmpty = cb.equal(root.get("gradeLevel"), "");
                predicates.add(cb.or(gradeIn, gradeNull, gradeEmpty));
            }

            // 题型筛选
            if (questionType != null && !questionType.isBlank()) {
                predicates.add(cb.equal(root.get("questionType"), questionType));
            }

            // 私域隔离：公域 OR 关联老师的私域题
            Predicate sharedTrue = cb.equal(root.get("shared"), true);
            if (!finalTeacherUserIds.isEmpty()) {
                Predicate fromMyTeacher = root.get("teacherId").in(finalTeacherUserIds);
                predicates.add(cb.or(sharedTrue, fromMyTeacher));
            } else {
                predicates.add(sharedTrue);
            }

            return cb.and(predicates.toArray(new Predicate[0]));
        };
        Page<Question> questionPage = questionRepository.findAll(spec, pageable);
        log.info("学生新题查询: subject={}, gradeList={}, 结果={}条", subject, gradeList, questionPage.getTotalElements());

        Map<Long, String> kpNameMap = resolveKpNameMap(questionPage.getContent());
        List<QuestionVO> list = toVOList(questionPage.getContent(), Collections.emptyMap(), kpNameMap);
        // 共享新题的掌握度/完成状态按学生隔离，覆盖当前学生进度
        overlayProgress(list, student.getId());

        return QuestionPageVO.builder()
                .list(list)
                .total(questionPage.getTotalElements())
                .page(page)
                .pageSize(pageSize)
                .build();
    }

    // ==================== 内部辅助方法 ====================

    /**
     * 构建老师端题目动态查询条件（7维筛选）
     */
    private Specification<Question> buildTeacherQuestionSpec(String subject, List<Long> kpQuestionIds, String type,
                                                              Long studentId, String gradeLevel, String date,
                                                              String questionType) {
        // 学生筛选走关联表（兼容存量单列 student_id）：提前批量取题目ID，避免在 lambda 内查库
        List<Long> studentLinkedQuestionIds = null;
        if (studentId != null) {
            studentLinkedQuestionIds = questionStudentRepository.findQuestionIdsByStudentId(studentId);
        }
        final List<Long> finalStudentLinkedIds = studentLinkedQuestionIds;
        return (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();

            // 学科筛选（必填）
            predicates.add(cb.equal(root.get("subject"), subject));

            // 知识点筛选：走 question_knowledge_point 中间表（索引精确匹配，消除前缀歧义）
            if (kpQuestionIds != null) {
                if (kpQuestionIds.isEmpty()) {
                    predicates.add(cb.disjunction()); // 该知识点无题 → 返回空
                } else {
                    predicates.add(root.get("id").in(kpQuestionIds));
                }
            }

            // 类型筛选：WRONG / NEW
            if (type != null && !type.isBlank()) {
                predicates.add(cb.equal(root.get("type"), type));
            }

            // 学生筛选：关联表包含该学生 OR 兼容单列 student_id
            if (studentId != null) {
                Predicate linked = finalStudentLinkedIds == null || finalStudentLinkedIds.isEmpty()
                        ? cb.disjunction()
                        : root.get("id").in(finalStudentLinkedIds);
                predicates.add(cb.or(linked, cb.equal(root.get("studentId"), studentId)));
            }

            // 年级筛选
            if (gradeLevel != null && !gradeLevel.isBlank() && !"all".equals(gradeLevel)) {
                predicates.add(cb.like(root.get("gradeLevel"), gradeLevel + "%"));
            }

            // 日期筛选
            if (date != null && !date.isBlank()) {
                try {
                    LocalDate localDate = LocalDate.parse(date, DateTimeFormatter.ISO_LOCAL_DATE);
                    predicates.add(cb.equal(root.get("createdAt").as(LocalDate.class), localDate));
                } catch (Exception e) {
                    log.warn("日期格式错误: {}", date);
                }
            }

            // 题型筛选
            if (questionType != null && !questionType.isBlank()) {
                predicates.add(cb.equal(root.get("questionType"), questionType));
            }

            // 权限隔离：
            //  - 老师自建题(source!=STUDENT)：公域(shared=true) 或 本人(teacherId=当前)
            //  - 学生错题(source=STUDENT)：仅绑定老师(teacher_student 关系)可见，不受 shared 影响
            Long currentTeacherId = getCurrentUserId();
            List<Long> boundStudentIds = teacherStudentRepository.findByTeacherId(currentTeacherId)
                    .stream().map(TeacherStudent::getStudentId).toList();

            Predicate teacherOrPublic = cb.and(
                    cb.notEqual(root.get("source"), "STUDENT"),
                    cb.or(cb.equal(root.get("shared"), true), cb.equal(root.get("teacherId"), currentTeacherId))
            );
            Predicate boundStudentQ = boundStudentIds.isEmpty()
                    ? cb.disjunction()
                    : cb.and(cb.equal(root.get("source"), "STUDENT"), root.get("studentId").in(boundStudentIds));
            predicates.add(cb.or(teacherOrPublic, boundStudentQ));

            return cb.and(predicates.toArray(new Predicate[0]));
        };
    }

    /**
     * 批量解析知识点 ID → 名称映射
     * knowledgePointIds 如 "3,7,12" → 查库后返回 {3L:"一元一次方程", 7L:"全等三角形", ...}
     */
    private Map<Long, String> resolveKpNameMap(List<Question> questions) {
        Set<Long> allKpIds = questions.stream()
                .map(Question::getKnowledgePointIds)
                .filter(ids -> ids != null && !ids.isBlank())
                .flatMap(ids -> Arrays.stream(ids.split(",")))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .map(Long::valueOf)
                .collect(Collectors.toSet());
        if (allKpIds.isEmpty()) return Collections.emptyMap();
        return knowledgePointRepository.findAllById(allKpIds).stream()
                .collect(Collectors.toMap(
                        kp -> kp.getId(),
                        kp -> kp.getName(),
                        (a, b) -> a));
    }

    /** 解析单条题目的知识点名称（从 knowledgePointIds 如 "1,3,7" → "有理数运算,一元一次方程" */
    private String resolveKpNames(String knowledgePointIds, Map<Long, String> kpNameMap) {
        if (knowledgePointIds == null || knowledgePointIds.isBlank() || kpNameMap.isEmpty()) return null;
        return Arrays.stream(knowledgePointIds.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .map(id -> kpNameMap.getOrDefault(Long.valueOf(id), id))
                .collect(Collectors.joining(","));
    }

    /** 批量转 VO：统一解析关联学生ID与姓名，避免 N+1 */
    private List<QuestionVO> toVOList(List<Question> questions,
                                      Map<Long, String> teacherNameMap, Map<Long, String> kpNameMap) {
        if (questions == null || questions.isEmpty()) return Collections.emptyList();
        Map<Long, List<Long>> studentIdsMap = loadStudentIdsMap(questions);
        Set<Long> allStudentIds = studentIdsMap.values().stream()
                .flatMap(List::stream)
                .collect(Collectors.toSet());
        Map<Long, String> studentNameMap = allStudentIds.isEmpty()
                ? Collections.emptyMap()
                : studentRepository.findAllById(allStudentIds).stream()
                        .collect(Collectors.toMap(Student::getId, Student::getName));
        return questions.stream()
                .map(q -> toVO(q, studentIdsMap, studentNameMap, teacherNameMap, kpNameMap))
                .collect(Collectors.toList());
    }

    /** Question → QuestionVO */
    private QuestionVO toVO(Question q, Map<Long, List<Long>> studentIdsMap,
                            Map<Long, String> studentNameMap,
                            Map<Long, String> teacherNameMap, Map<Long, String> kpNameMap) {
        List<Long> studentIds = studentIdsMap.getOrDefault(q.getId(),
                q.getStudentId() != null ? List.of(q.getStudentId()) : Collections.emptyList());
        Long firstStudentId = studentIds.isEmpty() ? null : studentIds.get(0);
        String studentName = firstStudentId != null
                ? studentNameMap.getOrDefault(firstStudentId, null)
                : null;
        List<String> studentNames = studentIds.stream()
                .map(studentNameMap::get)
                .collect(Collectors.toList());
        String teacherName = q.getTeacherId() != null
                ? teacherNameMap.getOrDefault(q.getTeacherId(), null)
                : null;

        return QuestionVO.builder()
                .id(q.getId())
                .subject(q.getSubject())
                .type(q.getType())
                .source(q.getSource())
                .studentId(firstStudentId)
                .studentName(studentName)
                .studentIds(new ArrayList<>(studentIds))
                .studentNames(studentNames)
                .teacherId(q.getTeacherId())
                .teacherName(teacherName)
                .originalImageUrl(q.getOriginalImageUrl())
                .diagramImageUrl(q.getDiagramImageUrl())
                .diagramStatus(q.getDiagramStatus())
                .aiExtractedText(q.getAiExtractedText())
                .title(q.getTitle())
                .knowledgePointIds(q.getKnowledgePointIds())
                .knowledgePointNames(resolveKpNames(q.getKnowledgePointIds(), kpNameMap))
                .answer(q.getAnswer())
                .analysis(q.getAnalysis())
                .solution(q.getSolution())
                .similarJson(q.getSimilarJson())
                .teacherAnalysis(q.getTeacherAnalysis())
                .teacherAnalysisImage(q.getTeacherAnalysisImage())
                .teacherAnalysisImageType(q.getTeacherAnalysisImageType())
                .difficulty(q.getDifficulty())
                .mastery(q.getMastery())
                .completed(q.getCompleted())
                .questionType(q.getQuestionType())
                .shared("STUDENT".equals(q.getSource()) ? Boolean.FALSE : q.getShared())
                .errorType(q.getErrorType())
                .gradeLevel(q.getGradeLevel())
                .createdAt(q.getCreatedAt())
                .updatedAt(q.getUpdatedAt())
                .build();
    }

    // ==================== 学生错题录入 ====================

    @Override
    @Transactional
    public QuestionVO addWrongQuestion(String subject, Map<String, Object> body) {
        Student student = checkStudent();

        Question q = new Question();
        q.setSubject(subject);
        q.setType("WRONG");
        q.setSource("STUDENT");
        q.setStudentId(student.getId());
        q.setShared(false); // 学生错题恒私有，不可转共享
        q.setTitle((String) body.get("title"));
        q.setKnowledgePointIds(null); // 待老师标识
        q.setDifficulty(getString(body, "difficulty", "MEDIUM"));
        q.setGradeLevel(getString(body, "gradeLevel", ""));
        q.setAnalysis((String) body.get("analysis"));
        q.setSolution(getString(body, "solution", ""));
        q.setErrorType(getString(body, "errorType", ""));
        q.setMastery("UNMASTERED");
        q.setAnswer(getString(body, "answer", ""));
        q.setOriginalImageUrl(imageStorageService.persistIfBase64(getString(body, "originalImageUrl", ""), "original"));
        q.setDiagramImageUrl(imageStorageService.persistIfBase64(getString(body, "diagramImageUrl", ""), "diagram"));

        questionRepository.save(q);
        replaceStudentLinks(q.getId(), List.of(student.getId()));
        log.info("学生 {} 录入错题: id={}, subject={}, title={}", student.getId(), q.getId(), subject,
                q.getTitle() != null ? q.getTitle().substring(0, Math.min(30, q.getTitle().length())) : "");

        return toVOList(List.of(q), Collections.emptyMap(), Collections.emptyMap()).get(0);
    }

    // ==================== 学生掌握度更新 ====================

    @Override
    @Transactional
    public void updateMastery(Long questionId, Map<String, Object> body) {
        Student student = checkStudent();

        Question q = questionRepository.findById(questionId)
                .orElseThrow(() -> new BusinessException(404, "题目不存在"));

        // 越权校验：
        //  - 学生私有错题(source=STUDENT)：仅本人可改
        //  - 老师上传错题(source=TEACHER,type=WRONG)：关联学生集合非空且包含当前学生才可改
        //  - 共享新题(NEW)：任意学生可练
        if ("STUDENT".equals(q.getSource())) {
            if (q.getStudentId() != null && !q.getStudentId().equals(student.getId())) {
                throw new BusinessException(403, "无权操作他人题目");
            }
        } else if ("WRONG".equals(q.getType())) {
            List<Long> associated = loadStudentIds(q);
            if (associated.isEmpty() || !associated.contains(student.getId())) {
                throw new BusinessException(403, "无权操作他人题目");
            }
        }

        String mastery = parseMastery(body.get("mastery"));
        Boolean completed = parseCompleted(body.get("completed"));

        if ("STUDENT".equals(q.getSource())) {
            // 学生私有错题：进度直接落在题行上（一行一学生，无并发覆盖）
            if (mastery != null) q.setMastery(mastery);
            if (completed != null) q.setCompleted(completed);
            Object answerVal = body.get("answer");
            if (answerVal instanceof String s && !s.isBlank()) {
                q.setAnswer(s);
            }
            questionRepository.save(q);
            log.info("学生更新错题掌握度: questionId={}, mastery={}, completed={}",
                    questionId, q.getMastery(), q.getCompleted());
        } else {
            // 老师上传的题目（共享新题 / 错题，错题可能多学生）：
            // 进度写入 student_question_progress，按 (student_id, question_id) 隔离
            StudentQuestionProgress p = studentQuestionProgressRepository
                    .findByStudentIdAndQuestionId(student.getId(), questionId)
                    .orElseGet(() -> StudentQuestionProgress.builder()
                            .studentId(student.getId())
                            .questionId(questionId)
                            .mastery("UNMASTERED")
                            .completed(false)
                            .build());
            if (mastery != null) p.setMastery(mastery);
            if (completed != null) p.setCompleted(completed);
            studentQuestionProgressRepository.save(p);
            // answer 是老师上传题目的正确答案，学生不得修改，忽略
            log.info("学生更新题目进度: questionId={}, studentId={}, mastery={}, completed={}",
                    questionId, student.getId(), p.getMastery(), p.getCompleted());
        }
    }

    /** 解析 mastery（仅接受 UNMASTERED/FAMILIAR/MASTERED），缺失或非法返回 null */
    private String parseMastery(Object val) {
        if (val == null) return null;
        String s = val instanceof String str ? str : String.valueOf(val);
        return switch (s) {
            case "UNMASTERED", "FAMILIAR", "MASTERED" -> s;
            default -> null;
        };
    }

    /** 解析 completed（boolean / 0/1 / "true"/"1"），缺失返回 null */
    private Boolean parseCompleted(Object val) {
        if (val == null) return null;
        if (val instanceof Boolean b) return b;
        if (val instanceof Number n) return n.intValue() != 0;
        if (val instanceof String s) return "true".equalsIgnoreCase(s) || "1".equals(s);
        return null;
    }

    /** 共享新题：把当前学生的掌握度/完成状态从 student_question_progress 覆盖到 VO */
    private void overlayProgress(List<QuestionVO> list, Long studentId) {
        if (list.isEmpty()) return;
        List<Long> qids = list.stream()
                .map(QuestionVO::getId)
                .filter(Objects::nonNull)
                .toList();
        Map<Long, StudentQuestionProgress> m = studentQuestionProgressRepository
                .findByStudentIdAndQuestionIdIn(studentId, qids).stream()
                .collect(Collectors.toMap(StudentQuestionProgress::getQuestionId, p -> p, (a, b) -> a));
        for (QuestionVO vo : list) {
            StudentQuestionProgress p = m.get(vo.getId());
            if (p != null) {
                if (p.getMastery() != null) vo.setMastery(p.getMastery());
                vo.setCompleted(p.getCompleted());
            }
        }
    }

    // ==================== 同类题目推荐 ====================

    @Override
    @Transactional(readOnly = true)
    public List<QuestionVO> listSimilarQuestions(String subject, Long kpId, int count, Long excludeId) {
        checkStudent();

        // 走 question_knowledge_point 中间表索引精确匹配，替代 CSV 列 LIKE
        List<Long> kpQuestionIds = questionKnowledgePointRepository.findQuestionIdsByKnowledgePointId(kpId);
        if (kpQuestionIds.isEmpty()) return Collections.emptyList();

        Specification<Question> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(cb.equal(root.get("subject"), subject));
            predicates.add(root.get("id").in(kpQuestionIds));
            if (excludeId != null) {
                predicates.add(cb.notEqual(root.get("id"), excludeId));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };

        List<Question> all = questionRepository.findAll(spec, Sort.by(Sort.Direction.DESC, "id"));
        log.info("同知识点题目查询: subject={}, kpId={}, 匹配{}道", subject, kpId, all.size());

        // 随机打乱，取前 count 道
        Collections.shuffle(all);
        List<Question> picked = all.stream().limit(count).collect(Collectors.toList());

        Map<Long, String> kpNameMap = resolveKpNameMap(picked);
        return toVOList(picked, Collections.emptyMap(), kpNameMap);
    }

    private String getString(Map<String, Object> body, String key, String defaultValue) {
        Object val = body.get(key);
        return val instanceof String s && !s.isBlank() ? s : defaultValue;
    }

    /** 重建题目-知识点关联：先清后写（与 knowledge_point_ids CSV 列保持同步） */
    private void replaceKnowledgePointLinks(Long questionId, String kpIdsCsv) {
        questionKnowledgePointRepository.deleteByQuestionId(questionId);
        // 强制 flush：派生删除(deleteByQuestionId)与后续 saveAll 在同一事务时，
        // Hibernate 默认 flush 顺序是 insert 先于 delete，若新旧关联存在重叠 kpId
        // 会撞 question_knowledge_point.uk_question_kp 唯一约束，必须先让 DELETE 落库
        questionKnowledgePointRepository.flush();
        if (kpIdsCsv == null || kpIdsCsv.isBlank()) return;
        Set<Long> ids = Arrays.stream(kpIdsCsv.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .map(Long::valueOf)
                .collect(Collectors.toSet());
        List<QuestionKnowledgePoint> links = ids.stream()
                .map(kpId -> QuestionKnowledgePoint.builder()
                        .questionId(questionId)
                        .knowledgePointId(kpId)
                        .build())
                .collect(Collectors.toList());
        if (!links.isEmpty()) {
            questionKnowledgePointRepository.saveAll(links);
        }
    }
}