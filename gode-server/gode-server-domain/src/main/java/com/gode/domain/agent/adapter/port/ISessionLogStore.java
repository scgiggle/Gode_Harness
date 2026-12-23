package com.gode.domain.agent.adapter.port;

import com.gode.domain.agent.model.valobj.session.SessionEvent;

import java.util.List;

/**
 * 持久事件日志。实现方持有会话写入权，close 时释放资源。
 * 此接口不执行模型或工具，不改变事件的序号、时间和消息操作。
 */
public interface ISessionLogStore extends AutoCloseable {

    /** 按原序号加载；不存在的会话返回空列表。 */
    List<SessionEvent> load(String sessionId);

    /**
     * 追加已经由 SessionLog 校验的一批事件。
     * expectedRevision 是追加前的事件数量；不匹配则拒绝写入。
     * 同一批次必须整体恢复，返回成功前应完成磁盘同步。
     */
    void append(String sessionId, long expectedRevision, List<SessionEvent> events);

    @Override
    void close();
}
