package com.gode.domain.agent.service.runtime.plugin.builtin;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gode.domain.agent.service.runtime.approval.WriteApprovalPolicy;
import com.gode.domain.agent.service.runtime.plugin.*;
import com.gode.domain.agent.service.runtime.task.SessionTaskService;
import com.gode.domain.agent.service.runtime.tool.builtin.TodoWriteTool;

/** 注册会话清单与写入审批策略，停止时由原有作用域撤销。 */
public final class TaskAndApprovalPlugin implements HarnessPlugin {
    private final SessionTaskService tasks;
    private final ObjectMapper json;
    private final boolean approveWrites;
    public TaskAndApprovalPlugin(SessionTaskService tasks, ObjectMapper json, boolean approveWrites) {
        this.tasks = tasks; this.json = json; this.approveWrites = approveWrites;
    }
    public String id() { return "task-and-approval"; }
    public void apply(PluginContext context) {
        context.register(new TodoWriteTool(tasks, json));
        if (approveWrites) context.interceptTools(new WriteApprovalPolicy());
    }
}
