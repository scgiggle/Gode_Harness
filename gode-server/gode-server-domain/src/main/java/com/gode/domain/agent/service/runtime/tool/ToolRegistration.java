package com.gode.domain.agent.service.runtime.tool;

/**
 * 一次工具注册对应的撤销句柄。
 */
@FunctionalInterface
public interface ToolRegistration extends AutoCloseable {

    /**
     * 撤销本次注册。
     *
     * 重复调用应当无效，不能误删后来注册的工具。
     * 这里只撤销注册，不负责中断执行或关闭工具资源。
     */
    @Override
    void close();
}
