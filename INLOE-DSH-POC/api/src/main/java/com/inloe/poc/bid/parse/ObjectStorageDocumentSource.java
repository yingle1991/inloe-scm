package com.inloe.poc.bid.parse;

import com.inloe.poc.bid.BidDocumentView;
import com.inloe.poc.bid.tools.BidToolException;
import com.inloe.poc.storage.ObjectStorageException;
import com.inloe.poc.storage.ObjectStorageProperties;
import com.inloe.poc.storage.ObjectStorageService;

/** 从 S3 兼容存储读取原件；读取上限与上传上限一致，防止超大对象占满堆。 */
public class ObjectStorageDocumentSource implements BidDocumentSource {

    private final ObjectStorageService storage;
    private final ObjectStorageProperties props;

    public ObjectStorageDocumentSource(ObjectStorageService storage, ObjectStorageProperties props) {
        this.storage = storage;
        this.props = props;
    }

    @Override
    public byte[] read(BidDocumentView document) {
        try {
            return storage.readAll(document.tenantId(), document.projectId(),
                    document.storageKey(), props.maxObjectBytes());
        } catch (ObjectStorageException e) {
            throw BidToolException.storageUnavailable("读取原件失败：" + e.getMessage());
        }
    }
}
