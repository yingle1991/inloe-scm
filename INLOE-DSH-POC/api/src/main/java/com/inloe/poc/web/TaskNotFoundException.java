package com.inloe.poc.web;

/**
 * 任务尚未投影到业务库（或不存在），对业务侧表现为 404。
 */
public class TaskNotFoundException extends RuntimeException {

    public TaskNotFoundException(String taskId) {
        super("任务不存在或尚未投影：" + taskId);
    }
}
