package com.fa.org.app;

import com.fa.infra.config.RedisTopicListener;
import org.springframework.context.annotation.Bean;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * 变更事件 → 广播的事务闸门。
 *
 * <p>事件都在事务内发布，这里 AFTER_COMMIT 才真正广播：事务回滚时事件静默
 * 作废，前端不会收到「数据库里根本没发生」的变更。这是「提交了才广播、
 * 失败不影响业务」语义的实现点——所以 Service 里发布事件必须放在写库成功
 * 之后、且不能在 REQUIRES_NEW 之类独立事务里提前广播。
 *
 * <p>{@code fallbackExecution = true} 兜底非事务写路径（学生 CSV 导入的
 * 逐批自动提交、系统内部调用）：没有事务时立即广播。默认 false 会把这类
 * 事件静默丢弃，表现为「导入成功了但前端不刷新」。
 */
@Component
public class AdminChangeListener {

    private final AdminChangeBroadcaster broadcaster;

    public AdminChangeListener(AdminChangeBroadcaster broadcaster) {
        this.broadcaster = broadcaster;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void on(AdminChangeEvent event) {
        broadcaster.broadcast(event);
    }

    @Bean
    public RedisTopicListener adminChangeRedisListener() {
        return new RedisTopicListener(AdminChangeBroadcaster.CHANNEL, broadcaster::deliverLocal);
    }
}
