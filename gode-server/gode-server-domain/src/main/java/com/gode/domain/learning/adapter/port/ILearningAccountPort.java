package com.gode.domain.learning.adapter.port;

/** 本轮可信桌面账号，模型不能通过参数指定或更换归属。 */
public interface ILearningAccountPort {
    String owner(String sessionId);
}
