package com.inloe.poc.org;

/** 组织维护的用户可见错误。 */
public class OrgException extends RuntimeException {

    public OrgException(String message) {
        super(message);
    }
}
