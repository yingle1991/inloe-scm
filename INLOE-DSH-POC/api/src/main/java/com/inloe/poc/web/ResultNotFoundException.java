package com.inloe.poc.web;

/**
 * 任务没有可导出的结果（失败/取消/超时或完成但结果为空），对业务侧表现为 404。
 */
public class ResultNotFoundException extends RuntimeException {

    public ResultNotFoundException(String taskId) {
        super("任务没有可导出的结果：" + taskId);
    }
}
