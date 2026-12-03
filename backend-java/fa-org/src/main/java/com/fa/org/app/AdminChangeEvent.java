package com.fa.org.app;

/**
 * 管理端数据变更事件——「数据库变了，前端该刷新了」的最小通知。
 *
 * <p>只带 {@code type}（哪类实体变了）与 {@code scope}（影响范围，如
 * {@code student:12} / {@code class:5}），<b>不携带数据本体</b>：订阅者是全体
 * 在线教师/管理员，而列表数据要过 DataScope 权限过滤——把数据放进事件就得按
 * 每个订阅者的授权范围各算一份，等于把广播通道变成第二个读接口。所以事件
 * 只负责「喊一声」，前端收到后按自己当前页面 refetch，权限仍由 GET 接口把关。
 *
 * <p>发布时机：写 Service 在事务内 {@code publishEvent}，由
 * {@link AdminChangeListener} 在 AFTER_COMMIT 阶段广播——事务回滚时事件自动
 * 作废，前端不会收到「数据库里根本没发生」的变更。
 */
public record AdminChangeEvent(String type, String scope) {

    public static final String EVT_CLASS_CHANGED = "EVT_CLASS_CHANGED";
    public static final String EVT_STUDENT_CHANGED = "EVT_STUDENT_CHANGED";
    public static final String EVT_COURSE_CHANGED = "EVT_COURSE_CHANGED";
    public static final String EVT_COURSE_GRANT_CHANGED = "EVT_COURSE_GRANT_CHANGED";
    public static final String EVT_TEACHER_SCOPE_CHANGED = "EVT_TEACHER_SCOPE_CHANGED";
    public static final String EVT_FACE_CHANGED = "EVT_FACE_CHANGED";

    public static AdminChangeEvent classChanged(long classId) {
        return new AdminChangeEvent(EVT_CLASS_CHANGED, "class:" + classId);
    }

    public static AdminChangeEvent studentChanged(long studentId) {
        return new AdminChangeEvent(EVT_STUDENT_CHANGED, "student:" + studentId);
    }

    /** 批量导入：整班一个事件（scope 指向班级），前端刷新该班相关列表即可。 */
    public static AdminChangeEvent classStudentsChanged(long classId) {
        return new AdminChangeEvent(EVT_STUDENT_CHANGED, "class:" + classId);
    }

    public static AdminChangeEvent courseChanged(long courseId) {
        return new AdminChangeEvent(EVT_COURSE_CHANGED, "course:" + courseId);
    }

    /** 授权变动按课程定位：授权列表页以课程为维度 refetch。 */
    public static AdminChangeEvent courseGrantChanged(long courseId) {
        return new AdminChangeEvent(EVT_COURSE_GRANT_CHANGED, "course:" + courseId);
    }

    public static AdminChangeEvent teacherScopeChanged(long teacherId) {
        return new AdminChangeEvent(EVT_TEACHER_SCOPE_CHANGED, "teacher:" + teacherId);
    }

    public static AdminChangeEvent faceChanged(long studentId) {
        return new AdminChangeEvent(EVT_FACE_CHANGED, "student:" + studentId);
    }
}
